package com.calsoft.servicio;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import smile.base.cart.Loss;
import smile.data.DataFrame;
import smile.data.Tuple;
import smile.data.formula.Formula;
import smile.data.type.StructType;
import smile.math.MathEx;
import smile.regression.GradientTreeBoost;

/**
 * Modelo de machine learning para pronosticar el consumo diario de los insumos: gradient boosting
 * (cientos de árboles de regresión) de la librería Smile. Funciones puras, sin base de datos.
 *
 * Es UN solo modelo para todos los insumos. Cada fila del dataset es un insumo en un día:
 *  - Objetivo (y): el consumo de ese día dividido entre el nivel del insumo (su promedio de los
 *    28 días anteriores). Así el pollo y el rocoto se miden en la misma escala y el modelo aprende
 *    patrones comunes: "los sábados se consume un 40 % más que el promedio".
 *  - Variables: el insumo, el calendario (día de la semana, día del mes, mes, día de pago,
 *    feriado), las personas con reserva ese día y la historia reciente (consumo de hace 7 y 14
 *    días, promedio de la última semana, tendencia), también relativos al nivel.
 *
 * Para pronosticar varios días predice uno, lo agrega a la historia y sigue con el siguiente.
 * Las reservas de la primera semana ya están registradas; para los días más lejanos todavía no,
 * así que se usa lo típico de ese día de la semana (promedio de las 4 semanas anteriores).
 *
 * Validación: el modelo se prueba en varios cortes de 14 días (rolling origin) y se elige la
 * combinación de hiperparámetros con menor error.
 */
public final class ModeloML {

    public static final String NOMBRE = "Gradient Boosting";
    public static final String LIBRERIA = "Smile 3.1.1";
    /** Días con los que se calcula el nivel del insumo. */
    public static final int VENTANA = 28;
    /** Historia mínima de un insumo para formar parte del entrenamiento. */
    public static final int MIN_DIAS = 2 * VENTANA + 14;

    /** Hiperparámetros del gradient boosting. */
    public record Hiper(int arboles, int profundidadMax, int nodosMax, int tamanoNodo, double aprendizaje, double submuestra) {
        @Override
        public String toString() {
            return arboles + " árboles · hasta " + nodosMax + " hojas · aprendizaje " + aprendizaje + " · submuestra " + submuestra;
        }
    }

    /** Combinaciones que se prueban en la validación; se queda la de menor error. */
    public static final List<Hiper> CANDIDATOS = List.of(
            new Hiper(300, 20, 8, 5, 0.08, 0.7),
            new Hiper(400, 20, 16, 5, 0.05, 0.7),
            new Hiper(600, 20, 32, 5, 0.03, 0.7));

    /** Combinación por defecto (la del medio). */
    public static final Hiper HIPER = CANDIDATOS.get(1);

    /** Días de reservas que ya se conocen al pronosticar; después se usa lo típico. */
    public static final int DIAS_RESERVAS_CONOCIDAS = 7;

    /** Columnas del dataset; la primera es el objetivo. */
    static final String[] COLUMNAS = {"y", "insumo", "dia_semana", "dia_mes", "mes", "dia_pago", "feriado",
        "personas_reservadas", "consumo_hace_7_dias", "consumo_hace_14_dias", "promedio_ultima_semana", "tendencia"};

    /** Descripción de cada variable, para mostrarla en pantalla. */
    public static final Map<String, String> DESCRIPCION = Map.ofEntries(
            Map.entry("insumo", "Qué insumo es"),
            Map.entry("dia_semana", "Día de la semana"),
            Map.entry("dia_mes", "Día del mes"),
            Map.entry("mes", "Mes del año (temporada)"),
            Map.entry("dia_pago", "Quincena o fin de mes"),
            Map.entry("feriado", "Feriado nacional"),
            Map.entry("personas_reservadas", "Personas con reserva ese día"),
            Map.entry("consumo_hace_7_dias", "Consumo del mismo día de la semana anterior"),
            Map.entry("consumo_hace_14_dias", "Consumo del mismo día hace dos semanas"),
            Map.entry("promedio_ultima_semana", "Promedio de los últimos 7 días"),
            Map.entry("tendencia", "Últimas 4 semanas frente a las 4 anteriores"));

    static final StructType ESQUEMA = DataFrame.of(new double[1][COLUMNAS.length], COLUMNAS).schema();

    /**
     * Consumo diario de un insumo: y[t] es el consumo del día inicio + t. `reservas` tiene las
     * personas con reserva (no cancelada) de cada fecha, también las futuras ya registradas.
     */
    public record Serie(int insumoId, LocalDate inicio, double[] y, Map<LocalDate, Integer> reservas) {

        public Serie {
            reservas = reservas == null ? Map.of() : reservas;
        }

        public Serie(int insumoId, LocalDate inicio, double[] y) {
            this(insumoId, inicio, y, Map.of());
        }

        /** Personas reservadas en una fecha (0 si no hay). */
        public int personas(LocalDate dia) {
            return reservas.getOrDefault(dia, 0);
        }

        Serie conY(double[] otra) {
            return new Serie(insumoId, inicio, otra, reservas);
        }
    }

    /** Error de una combinación de hiperparámetros en la validación. */
    public record Busqueda(String hiperparametros, double error, boolean elegida) { }

    /** Resultado completo de la validación por cortes. */
    public record Validacion(Hiper hiper, double error, List<Busqueda> busqueda, List<Prueba> cortes) {

        /** El corte más reciente (las 2 últimas semanas), para comparar por insumo. */
        public Prueba ultimo() {
            return cortes.get(cortes.size() - 1);
        }
    }

    /** Resultado de probar el modelo con días que no vio. */
    public record Prueba(Map<Integer, double[]> real, Map<Integer, double[]> pronostico) {

        /** Error (WAPE) de un insumo. */
        public double error(int insumoId) {
            return Pronostico.wape(real.get(insumoId), pronostico.get(insumoId));
        }

        /** Error de todos los insumos juntos. */
        public double errorGlobal() {
            return wapeGlobal(real, pronostico);
        }

        /** real − pronóstico de cada día, para estimar el rango y el stock de seguridad. */
        public double[] errores(int insumoId) {
            double[] r = real.get(insumoId);
            double[] p = pronostico.get(insumoId);
            double[] e = new double[r.length];
            for (int i = 0; i < r.length; i++) {
                e[i] = r[i] - p[i];
            }
            return e;
        }
    }

    private ModeloML() {
    }

    // ---------- Dataset ----------

    /** Promedio de los 28 días anteriores a t. */
    static double nivel(double[] y, int t) {
        return media(y, t - VENTANA, t);
    }

    /**
     * Variables para predecir el día t usando solo y[0 .. t-1] (la posición 0 queda para el objetivo).
     * Devuelve null si todavía no hay 28 días de historia o el insumo no tuvo consumo.
     */
    static double[] variables(int insumoId, LocalDate dia, double[] y, int t, double personas) {
        if (t < VENTANA) {
            return null;
        }
        double nivel = nivel(y, t);
        if (nivel <= 0) {
            return null;
        }
        double anterior = t >= 2 * VENTANA ? media(y, t - 2 * VENTANA, t - VENTANA) : nivel;
        return new double[] {0, insumoId, dia.getDayOfWeek().getValue(), dia.getDayOfMonth(), dia.getMonthValue(),
            Calendario.esDiaDePago(dia) ? 1 : 0, Calendario.esFeriado(dia) ? 1 : 0, personas,
            y[t - 7] / nivel, y[t - 14] / nivel, media(y, t - 7, t) / nivel, anterior > 0 ? nivel / anterior : 1};
    }

    /** Todas las filas de entrenamiento de las series. */
    public static List<double[]> dataset(List<Serie> series) {
        List<double[]> filas = new ArrayList<>();
        for (Serie s : series) {
            for (int t = VENTANA; t < s.y().length; t++) {
                LocalDate dia = s.inicio().plusDays(t);
                double[] x = variables(s.insumoId(), dia, s.y(), t, s.personas(dia));
                if (x != null) {
                    x[0] = s.y()[t] / nivel(s.y(), t);
                    filas.add(x);
                }
            }
        }
        return filas;
    }

    /** Dataset en CSV, con la fecha y el consumo real además de las variables. */
    public static String csv(List<Serie> series, Map<Integer, String> nombres) {
        StringBuilder sb = new StringBuilder("fecha,insumo_id,insumo,consumo_real,nivel_28_dias,objetivo_relativo");
        for (int c = 2; c < COLUMNAS.length; c++) {
            sb.append(',').append(COLUMNAS[c]);
        }
        sb.append('\n');
        for (Serie s : series) {
            for (int t = VENTANA; t < s.y().length; t++) {
                LocalDate dia = s.inicio().plusDays(t);
                double[] x = variables(s.insumoId(), dia, s.y(), t, s.personas(dia));
                if (x == null) {
                    continue;
                }
                double nivel = nivel(s.y(), t);
                sb.append(dia).append(',').append(s.insumoId()).append(',')
                        .append(nombres.getOrDefault(s.insumoId(), "").replace(",", " ")).append(',')
                        .append(num(s.y()[t])).append(',').append(num(nivel)).append(',').append(num(s.y()[t] / nivel));
                for (int c = 2; c < x.length; c++) {
                    sb.append(',').append(num(x[c]));
                }
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    // ---------- Entrenamiento y pronóstico ----------

    /** Entrena el modelo con todas las series y los hiperparámetros por defecto. */
    public static GradientTreeBoost entrenar(List<Serie> series) {
        return entrenar(series, HIPER);
    }

    /** Entrena el modelo con todas las series. */
    public static GradientTreeBoost entrenar(List<Serie> series, Hiper hiper) {
        List<double[]> filas = dataset(series);
        if (filas.size() < 100) {
            throw new IllegalStateException("Hay muy pocos datos para entrenar (" + filas.size() + " filas)");
        }
        MathEx.setSeed(2026); // la submuestra es aleatoria: con la semilla, mismo dataset = mismo modelo
        DataFrame datos = DataFrame.of(filas.toArray(new double[0][]), COLUMNAS);
        return GradientTreeBoost.fit(Formula.lhs("y"), datos, Loss.ls(), hiper.arboles(), hiper.profundidadMax(),
                hiper.nodosMax(), hiper.tamanoNodo(), hiper.aprendizaje(), hiper.submuestra());
    }

    /** Pronostica h días después del final de la serie, día por día. */
    public static double[] pronosticar(GradientTreeBoost modelo, Serie s, int h) {
        int n = s.y().length;
        double[] y = Arrays.copyOf(s.y(), n + h);
        for (int t = n; t < n + h; t++) {
            LocalDate dia = s.inicio().plusDays(t);
            double personas = t - n < DIAS_RESERVAS_CONOCIDAS ? s.personas(dia) : personasTipicas(s, n, dia);
            double[] x = variables(s.insumoId(), dia, y, t, personas);
            y[t] = x == null ? 0 : Math.max(0, modelo.predict(Tuple.of(x, ESQUEMA)) * nivel(y, t));
        }
        return Arrays.copyOfRange(y, n, n + h);
    }

    /** Promedio de personas reservadas del mismo día de la semana en las 4 semanas antes del corte n. */
    static double personasTipicas(Serie s, int n, LocalDate dia) {
        LocalDate corte = s.inicio().plusDays(n);
        LocalDate d = dia;
        while (!d.isBefore(corte)) {
            d = d.minusWeeks(1);
        }
        double suma = 0;
        for (int k = 0; k < 4; k++) {
            suma += s.personas(d.minusWeeks(k));
        }
        return suma / 4;
    }

    /** Las series sin sus últimos `dias` días (lo que el modelo no debe ver al probarlo). */
    public static List<Serie> recortar(List<Serie> series, int dias) {
        return series.stream()
                .map(s -> s.conY(Arrays.copyOf(s.y(), s.y().length - dias)))
                .toList();
    }

    /** Pronostica los últimos `dias` días de cada serie con un modelo que no los vio. */
    public static Prueba probar(GradientTreeBoost modelo, List<Serie> series, int dias) {
        Map<Integer, double[]> real = new LinkedHashMap<>();
        Map<Integer, double[]> pronostico = new LinkedHashMap<>();
        for (Serie s : series) {
            int n = s.y().length;
            Serie pasado = s.conY(Arrays.copyOf(s.y(), n - dias));
            real.put(s.insumoId(), Arrays.copyOfRange(s.y(), n - dias, n));
            pronostico.put(s.insumoId(), pronosticar(modelo, pasado, dias));
        }
        return new Prueba(real, pronostico);
    }

    /**
     * Validación por cortes (rolling origin): para cada combinación de hiperparámetros entrena
     * `cortes` modelos, cada uno sin los días que luego pronostica (bloques de `dias` días, el
     * último termina ayer), y mide el error de todos los bloques juntos. Se elige la combinación
     * de menor error. Los entrenamientos corren en paralelo.
     */
    public static Validacion validar(List<Serie> series, List<Hiper> candidatos, int cortes, int dias) {
        record Tarea(int candidato, int corte) { }
        List<Tarea> tareas = new ArrayList<>();
        for (int c = 0; c < candidatos.size(); c++) {
            for (int k = 0; k < cortes; k++) {
                tareas.add(new Tarea(c, k));
            }
        }
        // corte k = 0 es el más antiguo; cada uno deja fuera (cortes − k) bloques
        Map<Tarea, Prueba> pruebas = tareas.parallelStream().collect(java.util.stream.Collectors.toConcurrentMap(
                t -> t, t -> {
                    List<Serie> hastaElBloque = recortar(series, (cortes - 1 - t.corte()) * dias);
                    GradientTreeBoost m = entrenar(recortar(hastaElBloque, dias), candidatos.get(t.candidato()));
                    return probar(m, hastaElBloque, dias);
                }));
        int mejor = 0;
        double[] error = new double[candidatos.size()];
        for (int c = 0; c < candidatos.size(); c++) {
            List<Prueba> l = new ArrayList<>();
            for (int k = 0; k < cortes; k++) {
                l.add(pruebas.get(new Tarea(c, k)));
            }
            error[c] = errorConjunto(l);
            if (error[c] < error[mejor]) {
                mejor = c;
            }
        }
        List<Busqueda> busqueda = new ArrayList<>();
        List<Prueba> elegidas = new ArrayList<>();
        for (int c = 0; c < candidatos.size(); c++) {
            busqueda.add(new Busqueda(candidatos.get(c).toString(), error[c], c == mejor));
        }
        for (int k = 0; k < cortes; k++) {
            elegidas.add(pruebas.get(new Tarea(mejor, k)));
        }
        return new Validacion(candidatos.get(mejor), error[mejor], busqueda, elegidas);
    }

    /** WAPE de varios cortes juntos. */
    public static double errorConjunto(List<Prueba> cortes) {
        double error = 0;
        double total = 0;
        for (Prueba p : cortes) {
            for (Map.Entry<Integer, double[]> e : p.real().entrySet()) {
                double[] q = p.pronostico().get(e.getKey());
                for (int i = 0; i < e.getValue().length; i++) {
                    error += Math.abs(e.getValue()[i] - q[i]);
                    total += e.getValue()[i];
                }
            }
        }
        return total == 0 ? 0 : error / total;
    }

    /** WAPE de varios insumos juntos: Σ|real − pronóstico| / Σ real. */
    public static double wapeGlobal(Map<Integer, double[]> real, Map<Integer, double[]> pronostico) {
        double error = 0;
        double total = 0;
        for (Map.Entry<Integer, double[]> e : real.entrySet()) {
            double[] p = pronostico.get(e.getKey());
            for (int i = 0; i < e.getValue().length; i++) {
                error += Math.abs(e.getValue()[i] - p[i]);
                total += e.getValue()[i];
            }
        }
        return total == 0 ? 0 : error / total;
    }

    /** Importancia de cada variable en %, de mayor a menor. */
    public static Map<String, Double> importancia(GradientTreeBoost modelo) {
        double[] imp = modelo.importance();
        StructType esquema = modelo.schema();
        double total = Arrays.stream(imp).sum();
        List<Map.Entry<String, Double>> lista = new ArrayList<>();
        for (int i = 0; i < imp.length; i++) {
            lista.add(Map.entry(esquema.name(i), total > 0 ? 100 * imp[i] / total : 0));
        }
        lista.sort(Map.Entry.<String, Double>comparingByValue().reversed());
        Map<String, Double> r = new LinkedHashMap<>();
        lista.forEach(e -> r.put(e.getKey(), e.getValue()));
        return r;
    }

    // ---------- Guardar y cargar ----------

    public static byte[] serializar(GradientTreeBoost modelo) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(modelo);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static GradientTreeBoost cargar(byte[] datos) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(datos))) {
            return (GradientTreeBoost) in.readObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    private static double media(double[] y, int desde, int hasta) {
        double s = 0;
        for (int i = desde; i < hasta; i++) {
            s += y[i];
        }
        return s / (hasta - desde);
    }

    private static String num(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }
}
