package com.calsoft.servicio;

import com.calsoft.modelo.Insumo;
import com.calsoft.repositorio.InsumoRepository;
import com.calsoft.servicio.Pronostico.Ajuste;
import com.calsoft.servicio.Pronostico.Evaluacion;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Módulo de IA de predicción de reposición (HU-05).
 *
 * Para cada insumo, con el consumo diario de las últimas 8 semanas (salidas del kardex):
 *
 *  1. ENTRENA varios modelos de series de tiempo: Holt-Winters (nivel, tendencia y estacionalidad
 *     semanal), suavizado exponencial y dos referencias simples (promedio de 4 semanas e
 *     ingenuo estacional). Cada modelo elige sus parámetros (α, β, γ) con la historia.
 *  2. EVALÚA con backtesting: entrena con las primeras 6 semanas y pronostica las 2 últimas,
 *     que no vio; mide el error real (WAPE) y elige el modelo que menos se equivocó.
 *  3. PRONOSTICA el periodo pedido con el modelo ganador, reentrenado con toda la historia, y
 *     da un rango probable a partir de su error.
 *  Además compite el modelo de machine learning entrenado (ModeloIaService): su error en las
 *  mismas 2 semanas de prueba se compara con los de arriba y, si es el menor, pronostica él.
 *  4. SUGIERE la compra: consumo estimado + colchón − stock actual, donde el colchón es el mayor
 *     entre el stock mínimo y el stock de seguridad (lo que puede variar el consumo mientras
 *     llega el pedido).
 */
@Service
public class PrediccionService {

    public static final int DIAS_HISTORIA = 56;
    /** Días finales que se reservan para evaluar los modelos (backtesting). */
    public static final int DIAS_PRUEBA = 14;
    /** Días que se muestran en el gráfico. */
    public static final int DIAS_GRAFICO = 28;
    /** Días que suele tardar el proveedor en entregar. */
    public static final int DIAS_ENTREGA = 2;
    /** Nivel de servicio del 95 %: el stock alcanza en 95 de cada 100 periodos. */
    private static final double Z = 1.65;

    /** Error de un modelo en el backtesting, en %. */
    public record ModeloEvaluado(String modelo, String parametros, BigDecimal error) { }

    /** Resultado del modelo para un insumo. */
    public record Prediccion(Insumo insumo, int horizonteDias, int diasConDatos, BigDecimal consumoDiario,
                             BigDecimal consumoEstimado, BigDecimal estimadoMinimo, BigDecimal estimadoMaximo,
                             BigDecimal stockSeguridad, BigDecimal sugerido, Integer diasCobertura,
                             String confianza, String tendencia, BigDecimal costoSugerido,
                             String modelo, String parametros, BigDecimal errorModelo, BigDecimal errorReferencia,
                             BigDecimal mejora, List<ModeloEvaluado> modelosEvaluados,
                             List<BigDecimal> historia, List<BigDecimal> pronostico, BigDecimal banda) {

        @JsonProperty("conviene")
        public boolean isConviene() {
            return sugerido.signum() > 0;
        }
    }

    private final InsumoRepository insumoRepo;
    private final JdbcTemplate jdbc;
    private final ModeloIaService modeloIa;

    public PrediccionService(InsumoRepository insumoRepo, JdbcTemplate jdbc, ModeloIaService modeloIa) {
        this.insumoRepo = insumoRepo;
        this.jdbc = jdbc;
        this.modeloIa = modeloIa;
    }

    /** Predicción para todos los insumos; primero los que conviene reponer. */
    @Transactional(readOnly = true)
    public List<Prediccion> predecir(int horizonte) {
        Map<Integer, double[]> series = consumoDiario();
        List<Prediccion> lista = new ArrayList<>();
        for (Insumo i : insumoRepo.findAllByOrderByNombreAsc()) {
            lista.add(calcular(i, series.get(i.getId()), horizonte));
        }
        lista.sort((a, b) -> a.isConviene() != b.isConviene()
                ? (a.isConviene() ? -1 : 1)
                : Integer.compare(cobertura(a), cobertura(b)));
        return lista;
    }

    /** Cantidad sugerida para un insumo (al crear una orden desde una alerta). */
    public BigDecimal sugeridoPara(Insumo insumo, int horizonte) {
        return calcular(insumo, consumoDiario().get(insumo.getId()), horizonte).sugerido();
    }

    private static int cobertura(Prediccion p) {
        return p.diasCobertura() == null ? Integer.MAX_VALUE : p.diasCobertura();
    }

    /** Serie histórica: insumoId → consumo de cada uno de los últimos 56 días (sin hoy). */
    Map<Integer, double[]> consumoDiario() {
        LocalDate inicio = LocalDate.now().minusDays(DIAS_HISTORIA);
        Map<Integer, double[]> series = new HashMap<>();
        jdbc.query("SELECT insumo_id, creado_en::date AS dia, SUM(cantidad) AS total FROM movimientos "
                + "WHERE tipo = 'SALIDA' AND creado_en >= CURRENT_DATE - " + DIAS_HISTORIA
                + " AND creado_en < CURRENT_DATE GROUP BY insumo_id, creado_en::date", rs -> {
                    int indice = (int) (rs.getDate("dia").toLocalDate().toEpochDay() - inicio.toEpochDay());
                    if (indice >= 0 && indice < DIAS_HISTORIA) {
                        series.computeIfAbsent(rs.getInt("insumo_id"), k -> new double[DIAS_HISTORIA])[indice] =
                                Math.max(0, rs.getBigDecimal("total").doubleValue());
                    }
                });
        return series;
    }

    Prediccion calcular(Insumo p, double[] serie, int horizonte) {
        double[] y = serie == null ? new double[DIAS_HISTORIA] : serie;
        int diasConDatos = (int) Arrays.stream(y).filter(v -> v > 0).count();

        String modelo;
        String parametros;
        double[] pronostico;
        double sigma;
        String confianza;
        BigDecimal errorModelo = null;
        BigDecimal errorReferencia = null;
        BigDecimal mejora = null;
        List<ModeloEvaluado> evaluados = new ArrayList<>();

        if (diasConDatos < 14) {
            // Sin historia suficiente para entrenar ni evaluar: promedio simple y confianza baja.
            Ajuste a = Pronostico.entrenar(Pronostico.PROMEDIO, y, horizonte);
            modelo = Pronostico.PROMEDIO + " (pocos datos)";
            parametros = "";
            pronostico = a.pronostico();
            sigma = Pronostico.desviacion(Arrays.stream(y).map(v -> v - a.pronostico()[0]).toArray());
            confianza = "Baja";
        } else {
            // 1-2) Entrena y evalúa los modelos con las 2 últimas semanas que no vieron.
            List<Evaluacion> ranking = new ArrayList<>(Pronostico.evaluar(y, DIAS_PRUEBA));
            // El modelo de machine learning compite con su error en la prueba de su entrenamiento.
            modeloIa.evaluacion(p.getId()).ifPresent(ranking::add);
            ranking.sort(Comparator.comparingDouble(Evaluacion::error));
            Evaluacion ganador = ranking.get(0);
            double referencia = ranking.stream().filter(e -> e.modelo().equals(Pronostico.PROMEDIO))
                    .findFirst().map(Evaluacion::error).orElse(Double.NaN);
            for (Evaluacion e : ranking) {
                evaluados.add(new ModeloEvaluado(e.modelo(), e.parametros(), porcentaje(e.error())));
            }
            // 3) Reentrena el ganador con toda la historia y pronostica (el de ML ya está entrenado).
            if (ganador.modelo().startsWith(ModeloML.NOMBRE)) {
                modelo = ganador.modelo();
                parametros = ganador.parametros();
                pronostico = modeloIa.pronosticar(p.getId(), y, horizonte);
            } else {
                Ajuste a = Pronostico.entrenar(ganador.modelo(), y, horizonte);
                modelo = a.modelo();
                parametros = a.parametros();
                pronostico = a.pronostico();
            }
            sigma = Pronostico.desviacion(ganador.errores());
            confianza = ganador.error() < 0.25 ? "Alta" : ganador.error() < 0.45 ? "Media" : "Baja";
            errorModelo = porcentaje(ganador.error());
            errorReferencia = porcentaje(referencia);
            if (referencia > 0) {
                mejora = porcentaje((referencia - ganador.error()) / referencia);
            }
        }

        double estimado = Arrays.stream(pronostico).sum();
        double margen = Z * sigma * Math.sqrt(horizonte);
        double seguridad = Z * sigma * Math.sqrt(DIAS_ENTREGA);
        double colchon = Math.max(p.getStockMinimo().doubleValue(), seguridad);
        double stock = p.getStock().doubleValue();
        BigDecimal sugerido = BigDecimal.valueOf((long) Math.ceil(Math.max(0, estimado + colchon - stock - 1e-9)));
        double diario = estimado / horizonte;

        return new Prediccion(p, horizonte, diasConDatos, redondear(diario), redondear(estimado),
                redondear(Math.max(0, estimado - margen)), redondear(estimado + margen), redondear(seguridad),
                sugerido, diario > 0 ? (int) Math.floor(stock / diario) : null, confianza, tendencia(y),
                sugerido.multiply(p.getPrecio()).setScale(2, RoundingMode.HALF_UP),
                modelo, parametros, errorModelo, errorReferencia, mejora, evaluados,
                lista(Arrays.copyOfRange(y, y.length - DIAS_GRAFICO, y.length)), lista(pronostico),
                redondear(Z * sigma));
    }

    /** Últimas 2 semanas contra las 2 anteriores. */
    private static String tendencia(double[] y) {
        int n = y.length;
        double reciente = Arrays.stream(y, n - 14, n).sum();
        double anterior = Arrays.stream(y, n - 28, n - 14).sum();
        if (reciente == 0 && anterior == 0) {
            return "Sin datos";
        }
        if (anterior == 0) {
            return "Al alza";
        }
        double ratio = reciente / anterior;
        return ratio > 1.1 ? "Al alza" : ratio < 0.9 ? "A la baja" : "Estable";
    }

    private static List<BigDecimal> lista(double[] v) {
        return Arrays.stream(v).mapToObj(PrediccionService::redondear).toList();
    }

    private static BigDecimal porcentaje(double fraccion) {
        return Double.isNaN(fraccion) ? null : BigDecimal.valueOf(fraccion * 100).setScale(1, RoundingMode.HALF_UP);
    }

    private static BigDecimal redondear(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP);
    }
}
