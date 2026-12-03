package com.calsoft.servicio;

import com.calsoft.error.ValidacionException;
import com.calsoft.servicio.ModeloML.Prueba;
import com.calsoft.servicio.ModeloML.Serie;
import com.calsoft.servicio.Pronostico.Evaluacion;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.logging.Logger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import smile.regression.GradientTreeBoost;

/**
 * Entrena, evalúa, versiona y sirve el modelo de machine learning (ModeloML).
 *
 * Cada entrenamiento:
 *  1. Arma el dataset con el consumo diario de todos los insumos (salidas del kardex, hasta 3 años).
 *     Suma las personas con reserva de cada día (también las futuras ya registradas).
 *  2. Lo valida en 3 cortes de 2 semanas (rolling origin): por cada corte entrena sin esos días,
 *     los pronostica y mide el error (WAPE). Prueba 3 combinaciones de hiperparámetros y se queda
 *     con la de menor error. Mide Holt-Winters y el promedio simple en esos mismos días.
 *  3. Entrena el modelo final con todos los datos y lo guarda como una versión nueva en modelos_ia.
 *  4. La versión nueva se activa solo si le gana al promedio simple y su error no es peor que el de
 *     la versión activa (con un margen del 10 %, porque cada versión se prueba con semanas distintas).
 *
 * Se entrena al arrancar si no hay modelo, cada noche (calsoft.ia.cron) y con el botón "Reentrenar".
 */
@Service
public class ModeloIaService {

    private static final Logger LOG = Logger.getLogger(ModeloIaService.class.getName());
    /** Días del final que el modelo no ve al probarlo. */
    public static final int DIAS_PRUEBA = 14;
    /** Cortes de la validación (3 × 14 = 42 días evaluados). */
    public static final int CORTES = 3;
    /** Historia máxima que se usa para entrenar. */
    public static final int DIAS_MAX = 3 * 365;
    /** Cuánto peor puede salir una versión nueva frente a la activa y aun así reemplazarla. */
    private static final double MARGEN = 1.10;

    /** Modelo activo cargado en memoria, con su error por insumo en la prueba. */
    public record Activo(int version, String hiperparametros, GradientTreeBoost modelo, Map<Integer, Double> error,
                         Map<Integer, double[]> errores) { }

    /** Una versión del modelo (sin el modelo en sí). */
    public record VersionModelo(int version, String algoritmo, String hiperparametros, LocalDateTime entrenadoEn,
                                String origen, String usuario, int registros, int insumos, LocalDate datosDesde,
                                LocalDate datosHasta, BigDecimal segundos, BigDecimal errorModelo,
                                BigDecimal errorHoltWinters, BigDecimal errorPromedio, BigDecimal errorAnterior,
                                boolean activo, String decision) { }

    public record Importancia(String variable, String descripcion, BigDecimal porcentaje) { }

    public record ErrorInsumo(int insumoId, String insumo, BigDecimal errorModelo, BigDecimal errorHoltWinters) { }

    /** Lo que muestra la pantalla de entrenamiento. */
    public record Resumen(VersionModelo activo, List<Importancia> importancia, List<ErrorInsumo> porInsumo,
                          List<VersionModelo> versiones, List<ModeloML.Busqueda> busqueda, String libreria,
                          int diasPrueba, int cortes, String reentrenoAutomatico) { }

    /** Métricas de un insumo que se guardan en JSON. */
    record MetricaInsumo(String insumo, double error, double errorHoltWinters, double[] errores) { }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transaccion;
    private final String cron;
    private volatile Activo activo;
    private volatile boolean leido;

    public ModeloIaService(JdbcTemplate jdbc, ObjectMapper json, TransactionTemplate transaccion,
            @org.springframework.beans.factory.annotation.Value("${calsoft.ia.cron:0 0 3 * * *}") String cron) {
        this.jdbc = jdbc;
        this.json = json;
        this.transaccion = transaccion;
        this.cron = cron;
    }

    // ---------- Uso del modelo activo ----------

    public Optional<Activo> activo() {
        if (!leido) {
            cargarActivo();
        }
        return Optional.ofNullable(activo);
    }

    /** Error del modelo activo para un insumo, como un candidato más de la predicción. */
    public Optional<Evaluacion> evaluacion(int insumoId) {
        return activo().filter(a -> a.error().containsKey(insumoId))
                .map(a -> new Evaluacion(nombre(a.version()), parametros(a), a.error().get(insumoId),
                        a.errores().get(insumoId)));
    }

    /** Pronóstico de h días con el modelo activo; y es el consumo de los días anteriores a hoy. */
    public double[] pronosticar(int insumoId, double[] y, int h) {
        Activo a = activo().orElseThrow();
        return ModeloML.pronosticar(a.modelo(), new Serie(insumoId, LocalDate.now().minusDays(y.length), y, reservas()), h);
    }

    public static String nombre(int version) {
        return ModeloML.NOMBRE + " v" + version;
    }

    /** "Smile · 400 árboles · hasta 16 hojas" (lo que va antes de "· aprendizaje"). */
    private static String parametros(Activo a) {
        String h = a.hiperparametros() == null ? "" : a.hiperparametros();
        int corte = h.indexOf(" · aprendizaje");
        return "Smile · " + (corte > 0 ? h.substring(0, corte) : h);
    }

    private synchronized void cargarActivo() {
        if (leido) {
            return;
        }
        try {
            activo = jdbc.query("SELECT version, hiperparametros, metricas::text AS metricas, modelo FROM modelos_ia WHERE activo",
                    rs -> rs.next() ? armarActivo(rs.getInt("version"), rs.getString("hiperparametros"),
                            rs.getString("metricas"), rs.getBytes("modelo")) : null);
            if (activo != null && !compatible(activo.modelo())) {
                // Se entrenó con otras variables (versión anterior del sistema): ya no se puede usar.
                jdbc.update("UPDATE modelos_ia SET activo = FALSE, decision = decision || ' · Retirado: se entrenó con "
                        + "variables de una versión anterior del sistema' WHERE version = ?", activo.version());
                LOG.info("CalSoft IA: la v" + activo.version() + " usa variables antiguas; se entrenará una nueva");
                activo = null;
            }
        } catch (RuntimeException e) {
            LOG.warning("CalSoft IA: no se pudo cargar el modelo activo (" + e.getMessage() + "); se entrenará uno nuevo");
            activo = null;
        }
        leido = true;
    }

    /** ¿El modelo usa exactamente las variables de hoy? */
    private static boolean compatible(GradientTreeBoost modelo) {
        try {
            var esquema = modelo.schema();
            if (esquema.length() != ModeloML.COLUMNAS.length - 1) {
                return false;
            }
            for (int i = 0; i < esquema.length(); i++) {
                if (!esquema.name(i).equals(ModeloML.COLUMNAS[i + 1])) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Activo armarActivo(int version, String hiperparametros, String metricasJson, byte[] modelo) {
        Map<Integer, MetricaInsumo> metricas = leerMetricas(metricasJson);
        Map<Integer, Double> error = new HashMap<>();
        Map<Integer, double[]> errores = new HashMap<>();
        metricas.forEach((id, m) -> {
            error.put(id, m.error());
            errores.put(id, m.errores());
        });
        return new Activo(version, hiperparametros, ModeloML.cargar(modelo), error, errores);
    }

    // ---------- Entrenamiento ----------

    /** Al arrancar: si no hay un modelo activo que se pueda usar, entrena uno. */
    public void asegurarModelo() {
        if (activo().isPresent()) {
            return;
        }
        try {
            VersionModelo v = entrenar("Inicio", "sistema");
            LOG.info("CalSoft IA: modelo v" + v.version() + " entrenado con " + v.registros() + " registros");
        } catch (RuntimeException e) {
            LOG.warning("CalSoft IA: no se pudo entrenar el modelo al arrancar: " + e.getMessage());
        }
    }

    /** Reentrenamiento automático cada noche, con las ventas nuevas. */
    @Scheduled(cron = "${calsoft.ia.cron:0 0 3 * * *}")
    public void entrenarCadaNoche() {
        try {
            VersionModelo v = entrenar("Programado", "sistema");
            LOG.info("CalSoft IA: reentrenamiento nocturno, versión " + v.version() + ": " + v.decision());
        } catch (RuntimeException e) {
            LOG.warning("CalSoft IA: falló el reentrenamiento nocturno: " + e.getMessage());
        }
    }

    public synchronized VersionModelo entrenar(String origen, String usuario) {
        long inicio = System.nanoTime();
        List<Serie> series = series();
        if (series.isEmpty()) {
            throw new ValidacionException("No hay historia suficiente para entrenar: algún insumo necesita al menos "
                    + ModeloML.MIN_DIAS + " días de consumo");
        }
        Map<Integer, String> nombres = nombres();

        // 1) Validación en 3 cortes de 2 semanas y búsqueda de hiperparámetros.
        ModeloML.Validacion validacion = ModeloML.validar(series, ModeloML.CANDIDATOS, CORTES, DIAS_PRUEBA);
        double error = validacion.error();
        Prueba prueba = validacion.ultimo();

        // Referencias clásicas en esos mismos días (cada una con las 8 semanas antes del corte).
        List<Prueba> cortesHw = new ArrayList<>();
        List<Prueba> cortesPromedio = new ArrayList<>();
        for (int k = 0; k < CORTES; k++) {
            Prueba ml = validacion.cortes().get(k);
            Map<Integer, double[]> hw = new LinkedHashMap<>();
            Map<Integer, double[]> promedio = new LinkedHashMap<>();
            for (Serie s : ModeloML.recortar(series, (CORTES - 1 - k) * DIAS_PRUEBA)) {
                double[] y = Arrays.copyOfRange(s.y(), s.y().length - PrediccionService.DIAS_HISTORIA, s.y().length);
                double[] real = ml.real().get(s.insumoId());
                for (Evaluacion e : Pronostico.evaluar(y, DIAS_PRUEBA)) {
                    double[] p = new double[real.length];
                    for (int i = 0; i < real.length; i++) {
                        p[i] = real[i] - e.errores()[i];
                    }
                    if (e.modelo().equals(Pronostico.HOLT_WINTERS)) {
                        hw.put(s.insumoId(), p);
                    } else if (e.modelo().equals(Pronostico.PROMEDIO)) {
                        promedio.put(s.insumoId(), p);
                    }
                }
            }
            cortesHw.add(new Prueba(ml.real(), hw));
            cortesPromedio.add(new Prueba(ml.real(), promedio));
        }
        double errorHw = ModeloML.errorConjunto(cortesHw);
        double errorPromedio = ModeloML.errorConjunto(cortesPromedio);
        Map<Integer, double[]> holtWinters = cortesHw.get(CORTES - 1).pronostico();

        // 2) Modelo final con todos los datos.
        GradientTreeBoost modelo = ModeloML.entrenar(series, validacion.hiper());
        int registros = ModeloML.dataset(series).size();
        double segundos = (System.nanoTime() - inicio) / 1e9;

        // 3) ¿Reemplaza al activo?
        Double errorAnterior = jdbc.query("SELECT error_modelo FROM modelos_ia WHERE activo",
                rs -> rs.next() ? rs.getDouble(1) / 100 : null);
        Integer versionAnterior = activo().map(Activo::version).orElse(null);
        boolean leGanaAlPromedio = error < errorPromedio;
        boolean noEmpeora = errorAnterior == null || error <= errorAnterior * MARGEN;
        boolean activar = leGanaAlPromedio && noEmpeora;
        String decision;
        if (!leGanaAlPromedio) {
            decision = String.format("No se activó: su error (%.1f %%) no le gana al promedio simple (%.1f %%)",
                    error * 100, errorPromedio * 100);
        } else if (!noEmpeora) {
            decision = String.format("No se activó: su error (%.1f %%) es peor que el de la versión activa v%d (%.1f %%)",
                    error * 100, versionAnterior, errorAnterior * 100);
        } else if (errorAnterior == null) {
            boolean hayVersiones = jdbc.queryForObject("SELECT COUNT(*) FROM modelos_ia", Long.class) > 0;
            decision = hayVersiones ? "Activado: no había una versión activa compatible" : "Activado: primer modelo entrenado";
        } else {
            decision = String.format("Activado: reemplaza a la v%d (error %.1f %% → %.1f %%)",
                    versionAnterior, errorAnterior * 100, error * 100);
        }

        Map<Integer, MetricaInsumo> metricas = new LinkedHashMap<>();
        for (Serie s : series) {
            metricas.put(s.insumoId(), new MetricaInsumo(nombres.getOrDefault(s.insumoId(), "#" + s.insumoId()),
                    prueba.error(s.insumoId()),
                    Pronostico.wape(prueba.real().get(s.insumoId()), holtWinters.get(s.insumoId())),
                    prueba.errores(s.insumoId())));
        }
        String metricasJson = escribir(metricas);
        String importanciaJson = escribir(ModeloML.importancia(modelo));
        String busquedaJson = escribir(validacion.busqueda());
        String hiper = validacion.hiper().toString();
        byte[] bytes = ModeloML.serializar(modelo);
        LocalDate desde = series.stream().map(Serie::inicio).min(LocalDate::compareTo).orElseThrow();
        LocalDate hasta = LocalDate.now().minusDays(1);

        Integer version = transaccion.execute(estado -> {
            if (activar) {
                jdbc.update("UPDATE modelos_ia SET activo = FALSE WHERE activo");
            }
            return jdbc.queryForObject("INSERT INTO modelos_ia (version, algoritmo, hiperparametros, origen, usuario, "
                    + "registros, insumos, datos_desde, datos_hasta, segundos, error_modelo, error_holt_winters, "
                    + "error_promedio, error_anterior, activo, decision, metricas, importancia, busqueda, cortes, modelo) "
                    + "VALUES ((SELECT COALESCE(MAX(version), 0) + 1 FROM modelos_ia), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                    + "?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?) RETURNING version", Integer.class,
                    ModeloML.NOMBRE + " (" + ModeloML.LIBRERIA + ")", hiper, origen, usuario,
                    registros, series.size(), desde, hasta, redondear(segundos, 2), porcentaje(error),
                    porcentaje(errorHw), porcentaje(errorPromedio), errorAnterior == null ? null : porcentaje(errorAnterior),
                    activar, decision, metricasJson, importanciaJson, busquedaJson, CORTES, bytes);
        });
        if (activar) {
            activo = armarActivo(version, hiper, metricasJson, bytes);
            leido = true;
        }
        return version(version);
    }

    // ---------- Consultas ----------

    public Resumen resumen() {
        List<VersionModelo> versiones = jdbc.query("SELECT * FROM modelos_ia ORDER BY version DESC LIMIT 30",
                (rs, i) -> leerVersion(rs));
        VersionModelo actual = versiones.stream().filter(VersionModelo::activo).findFirst()
                .orElseGet(() -> activo().map(a -> version(a.version())).orElse(null));
        List<Importancia> importancia = new ArrayList<>();
        List<ErrorInsumo> porInsumo = new ArrayList<>();
        List<ModeloML.Busqueda> busqueda = new ArrayList<>();
        if (actual != null) {
            jdbc.query("SELECT importancia::text AS importancia, metricas::text AS metricas, busqueda::text AS busqueda "
                    + "FROM modelos_ia WHERE version = ?",
                    rs -> {
                        String b = rs.getString("busqueda");
                        if (b != null) {
                            busqueda.addAll(leer(b, new TypeReference<List<ModeloML.Busqueda>>() { }));
                        }
                        Map<String, Double> imp = leer(rs.getString("importancia"), new TypeReference<LinkedHashMap<String, Double>>() { });
                        imp.forEach((k, v) -> importancia.add(new Importancia(k, ModeloML.DESCRIPCION.getOrDefault(k, k), redondear(v, 1))));
                        leerMetricas(rs.getString("metricas")).forEach((id, m) -> porInsumo.add(
                                new ErrorInsumo(id, m.insumo(), redondear(m.error() * 100, 1), redondear(m.errorHoltWinters() * 100, 1))));
                    }, actual.version());
            // JSONB no conserva el orden de las claves: la más importante primero
            importancia.sort(Comparator.comparing(Importancia::porcentaje, Comparator.reverseOrder()));
        }
        String automatico = "-".equals(cron) ? "Desactivado" : "Cada noche (" + cron + ")";
        return new Resumen(actual, importancia, porInsumo, versiones, busqueda, ModeloML.LIBRERIA, DIAS_PRUEBA, CORTES,
                automatico);
    }

    /** Dataset de entrenamiento en CSV (el mismo que ve el modelo). */
    public String datasetCsv() {
        return ModeloML.csv(series(), nombres());
    }

    private VersionModelo version(int version) {
        return jdbc.queryForObject("SELECT * FROM modelos_ia WHERE version = ?", (rs, i) -> leerVersion(rs), version);
    }

    private static VersionModelo leerVersion(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp t = rs.getTimestamp("entrenado_en");
        java.sql.Date d = rs.getDate("datos_desde");
        java.sql.Date h = rs.getDate("datos_hasta");
        return new VersionModelo(rs.getInt("version"), rs.getString("algoritmo"), rs.getString("hiperparametros"),
                t.toLocalDateTime(), rs.getString("origen"), rs.getString("usuario"), rs.getInt("registros"),
                rs.getInt("insumos"), d == null ? null : d.toLocalDate(), h == null ? null : h.toLocalDate(),
                rs.getBigDecimal("segundos"), rs.getBigDecimal("error_modelo"), rs.getBigDecimal("error_holt_winters"),
                rs.getBigDecimal("error_promedio"), rs.getBigDecimal("error_anterior"), rs.getBoolean("activo"),
                rs.getString("decision"));
    }

    /** Consumo diario de cada insumo, desde su primer día con datos (máximo 3 años) hasta ayer. */
    List<Serie> series() {
        LocalDate ayer = LocalDate.now().minusDays(1);
        Map<Integer, TreeMap<LocalDate, Double>> datos = new TreeMap<>();
        jdbc.query("SELECT m.insumo_id, m.creado_en::date AS dia, SUM(m.cantidad) AS total FROM movimientos m "
                + "JOIN inventario i ON i.id = m.insumo_id WHERE m.tipo = 'SALIDA' AND m.creado_en >= CURRENT_DATE - "
                + DIAS_MAX + " AND m.creado_en < CURRENT_DATE GROUP BY m.insumo_id, m.creado_en::date", rs -> {
                    datos.computeIfAbsent(rs.getInt("insumo_id"), k -> new TreeMap<>())
                            .put(rs.getDate("dia").toLocalDate(), Math.max(0, rs.getBigDecimal("total").doubleValue()));
                });
        Map<LocalDate, Integer> reservas = reservas();
        List<Serie> series = new ArrayList<>();
        datos.forEach((id, dias) -> {
            LocalDate inicio = dias.firstKey();
            int n = (int) ChronoUnit.DAYS.between(inicio, ayer) + 1;
            if (n < ModeloML.MIN_DIAS) {
                return;
            }
            double[] y = new double[n];
            dias.forEach((dia, v) -> y[(int) ChronoUnit.DAYS.between(inicio, dia)] = v);
            series.add(new Serie(id, inicio, y, reservas));
        });
        return series;
    }

    /** Personas con reserva no cancelada por fecha, del pasado (máximo 3 años) y las ya registradas a futuro. */
    Map<LocalDate, Integer> reservas() {
        Map<LocalDate, Integer> m = new HashMap<>();
        jdbc.query("SELECT fecha, SUM(personas) AS personas FROM reservas WHERE estado <> 'Cancelada' "
                + "AND fecha >= CURRENT_DATE - " + (DIAS_MAX + 30) + " GROUP BY fecha", rs -> {
                    m.put(rs.getDate("fecha").toLocalDate(), rs.getInt("personas"));
                });
        return m;
    }

    private Map<Integer, String> nombres() {
        Map<Integer, String> m = new HashMap<>();
        jdbc.query("SELECT id, producto FROM inventario", rs -> {
            m.put(rs.getInt("id"), rs.getString("producto"));
        });
        return m;
    }

    // ---------- JSON y números ----------

    private Map<Integer, MetricaInsumo> leerMetricas(String texto) {
        return texto == null ? Map.of() : leer(texto, new TypeReference<LinkedHashMap<Integer, MetricaInsumo>>() { });
    }

    private <T> T leer(String texto, TypeReference<T> tipo) {
        try {
            return json.readValue(texto, tipo);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String escribir(Object valor) {
        try {
            return json.writeValueAsString(valor);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static BigDecimal porcentaje(double fraccion) {
        return redondear(fraccion * 100, 2);
    }

    private static BigDecimal redondear(double v, int decimales) {
        return BigDecimal.valueOf(v).setScale(decimales, RoundingMode.HALF_UP);
    }
}
