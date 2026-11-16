package com.calsoft.servicio;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Modelos de pronóstico de series de tiempo diarias (con estacionalidad semanal) y su evaluación.
 * Funciones puras, sin base de datos: reciben la serie de consumo y devuelven el pronóstico.
 *
 * Cada modelo se ENTRENA eligiendo los parámetros que menos se equivocan al predecir la propia
 * serie un día adelante. Después se EVALÚA con backtesting: se entrena con las primeras semanas,
 * se pronostican las últimas (que el modelo no vio) y se mide el error real. Gana el de menor error.
 */
public final class Pronostico {

    public static final String PROMEDIO = "Promedio de 4 semanas";
    public static final String INGENUO = "Ingenuo estacional";
    public static final String SUAVIZADO = "Suavizado exponencial";
    public static final String HOLT_WINTERS = "Holt-Winters";

    /** Días de la estación (una semana). */
    static final int M = 7;
    /** Amortiguación de la tendencia de Holt-Winters: evita que se dispare a 30 días. */
    static final double FI = 0.9;

    private static final double[] ALFAS = {0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9};
    private static final double[] BETAS = {0.0, 0.05, 0.1, 0.2};
    private static final double[] GAMMAS = {0.05, 0.1, 0.2, 0.3, 0.5};

    private Pronostico() {
    }

    /** Resultado de entrenar un modelo: sus parámetros y el pronóstico día por día. */
    public record Ajuste(String modelo, String parametros, double[] pronostico) { }

    /** Error de un modelo en el backtesting (WAPE: error absoluto total / consumo real total). */
    public record Evaluacion(String modelo, String parametros, double error, double[] errores) { }

    /** Entrena el modelo indicado con la serie y pronostica h días. */
    public static Ajuste entrenar(String modelo, double[] y, int h) {
        return switch (modelo) {
            case PROMEDIO -> promedio(y, h);
            case INGENUO -> ingenuoEstacional(y, h);
            case SUAVIZADO -> suavizado(y, h);
            case HOLT_WINTERS -> holtWinters(y, h);
            default -> throw new IllegalArgumentException(modelo);
        };
    }

    /** Modelos que se pueden entrenar con n días de historia. */
    public static List<String> candidatos(int n) {
        List<String> l = new ArrayList<>(List.of(PROMEDIO, INGENUO, SUAVIZADO));
        if (n >= 3 * M) {
            l.add(HOLT_WINTERS); // necesita 2 semanas para iniciar y al menos 1 para aprender
        }
        return l;
    }

    /**
     * Backtesting: entrena cada candidato con y[0 .. n-prueba) y lo compara con los últimos
     * `prueba` días. La lista sale ordenada del mejor al peor.
     */
    public static List<Evaluacion> evaluar(double[] y, int prueba) {
        double[] entreno = Arrays.copyOfRange(y, 0, y.length - prueba);
        double[] real = Arrays.copyOfRange(y, y.length - prueba, y.length);
        List<Evaluacion> lista = new ArrayList<>();
        for (String modelo : candidatos(entreno.length)) {
            Ajuste a = entrenar(modelo, entreno, prueba);
            double[] errores = new double[prueba];
            for (int i = 0; i < prueba; i++) {
                errores[i] = real[i] - a.pronostico()[i];
            }
            lista.add(new Evaluacion(modelo, a.parametros(), wape(real, a.pronostico()), errores));
        }
        lista.sort(Comparator.comparingDouble(Evaluacion::error)); // estable: ante empate, el más simple
        return lista;
    }

    /** Error porcentual ponderado: Σ|real − pronóstico| / Σ real. */
    static double wape(double[] real, double[] pronostico) {
        double error = 0;
        double total = 0;
        for (int i = 0; i < real.length; i++) {
            error += Math.abs(real[i] - pronostico[i]);
            total += real[i];
        }
        if (total == 0) {
            return error == 0 ? 0 : 1;
        }
        return error / total;
    }

    /** Desviación típica de los errores (raíz del error cuadrático medio). */
    static double desviacion(double[] errores) {
        double s = 0;
        for (double e : errores) {
            s += e * e;
        }
        return errores.length == 0 ? 0 : Math.sqrt(s / errores.length);
    }

    // ---------- Referencias simples (para saber si la IA aporta algo) ----------

    /** Repite el promedio de las últimas 4 semanas. */
    static Ajuste promedio(double[] y, int h) {
        int desde = Math.max(0, y.length - 4 * M);
        double media = Arrays.stream(y, desde, y.length).average().orElse(0);
        double[] f = new double[h];
        Arrays.fill(f, media);
        return new Ajuste(PROMEDIO, "", f);
    }

    /** Cada día repite lo que pasó el mismo día de la semana anterior. */
    static Ajuste ingenuoEstacional(double[] y, int h) {
        double[] f = new double[h];
        for (int k = 0; k < h; k++) {
            f[k] = y.length >= M ? y[y.length - M + (k % M)] : 0;
        }
        return new Ajuste(INGENUO, "", f);
    }

    // ---------- Modelos que aprenden parámetros ----------

    /** Suavizado exponencial simple: elige el α que menos se equivoca un día adelante. */
    static Ajuste suavizado(double[] y, int h) {
        double mejorAlfa = ALFAS[0];
        double mejorError = Double.MAX_VALUE;
        double mejorNivel = 0;
        for (double a : ALFAS) {
            double nivel = y.length > 0 ? y[0] : 0;
            double sse = 0;
            for (int t = 1; t < y.length; t++) {
                double e = y[t] - nivel;
                sse += e * e;
                nivel = a * y[t] + (1 - a) * nivel;
            }
            if (sse < mejorError) {
                mejorError = sse;
                mejorAlfa = a;
                mejorNivel = nivel;
            }
        }
        double[] f = new double[h];
        Arrays.fill(f, Math.max(0, mejorNivel));
        return new Ajuste(SUAVIZADO, String.format(Locale.ROOT, "α=%.2f", mejorAlfa), f);
    }

    /**
     * Holt-Winters aditivo con tendencia amortiguada: nivel (α), tendencia (β) y estacionalidad
     * semanal (γ). Prueba todas las combinaciones de la grilla y se queda con la de menor error.
     */
    static Ajuste holtWinters(double[] y, int h) {
        double[] mejor = null;
        double mejorError = Double.MAX_VALUE;
        for (double a : ALFAS) {
            for (double b : BETAS) {
                for (double g : GAMMAS) {
                    double[] r = holtWinters(y, a, b, g, h);
                    if (r[0] < mejorError) {
                        mejorError = r[0];
                        r[1] = a;
                        r[2] = b;
                        r[3] = g;
                        mejor = r;
                    }
                }
            }
        }
        return new Ajuste(HOLT_WINTERS, String.format(Locale.ROOT, "α=%.2f β=%.2f γ=%.2f", mejor[1], mejor[2], mejor[3]),
                Arrays.copyOfRange(mejor, 4, mejor.length));
    }

    /** Un ajuste con parámetros fijos. Devuelve {sse, α, β, γ (los llena quien llama), pronóstico[h]...}. */
    static double[] holtWinters(double[] y, double alfa, double beta, double gamma, int h) {
        int n = y.length;
        double nivel = media(y, 0, M);
        double tendencia = (media(y, M, 2 * M) - nivel) / M;
        double[] estacion = new double[M];
        for (int k = 0; k < M; k++) {
            estacion[k] = y[k] - nivel;
        }
        double sse = 0;
        for (int t = M; t < n; t++) {
            int d = t % M;
            double esperado = nivel + FI * tendencia + estacion[d];
            double e = y[t] - esperado;
            if (t >= 2 * M) {
                sse += e * e; // la segunda semana se usó para iniciar la tendencia
            }
            double nuevoNivel = alfa * (y[t] - estacion[d]) + (1 - alfa) * (nivel + FI * tendencia);
            tendencia = beta * (nuevoNivel - nivel) + (1 - beta) * FI * tendencia;
            estacion[d] = gamma * (y[t] - nuevoNivel) + (1 - gamma) * estacion[d];
            nivel = nuevoNivel;
        }
        double[] r = new double[4 + h];
        r[0] = sse;
        double amortiguado = 0;
        double potencia = 1;
        for (int k = 1; k <= h; k++) {
            potencia *= FI;
            amortiguado += potencia;
            r[3 + k] = Math.max(0, nivel + amortiguado * tendencia + estacion[(n + k - 1) % M]);
        }
        return r;
    }

    private static double media(double[] y, int desde, int hasta) {
        double s = 0;
        for (int i = desde; i < hasta; i++) {
            s += y[i];
        }
        return s / (hasta - desde);
    }
}
