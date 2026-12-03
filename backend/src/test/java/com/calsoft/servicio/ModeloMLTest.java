package com.calsoft.servicio;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.calsoft.servicio.ModeloML.Prueba;
import com.calsoft.servicio.ModeloML.Serie;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;
import smile.regression.GradientTreeBoost;

/** Pruebas del modelo de machine learning con series cuyo patrón conocemos de antemano. */
class ModeloMLTest {

    private static final LocalDate INICIO = LocalDate.of(2025, 1, 1);
    private static final double[] SEMANA = {0.8, 0.75, 0.85, 0.95, 1.25, 1.5, 1.4};

    /** Consumo con patrón semanal y +40 % en los días de pago, más un ruido de ±5 %. */
    private static Serie serie(int id, double base, int dias) {
        SplittableRandom azar = new SplittableRandom(id);
        double[] y = new double[dias];
        for (int t = 0; t < dias; t++) {
            LocalDate d = INICIO.plusDays(t);
            y[t] = base * SEMANA[d.getDayOfWeek().getValue() - 1] * (Calendario.esDiaDePago(d) ? 1.4 : 1)
                    * (0.95 + azar.nextDouble() * 0.1);
        }
        return new Serie(id, INICIO, y);
    }

    private static List<Serie> series() {
        return List.of(serie(1, 5, 400), serie(2, 8, 400), serie(3, 2, 400));
    }

    @Test
    void elModeloEntrenadoLeGanaAHoltWintersCuandoHayDiasDePago() {
        List<Serie> series = series();
        GradientTreeBoost modelo = ModeloML.entrenar(ModeloML.recortar(series, 28));
        Prueba prueba = ModeloML.probar(modelo, series, 28);

        // Holt-Winters solo ve la estacionalidad semanal: los días de pago lo sorprenden.
        List<double[]> reales = new ArrayList<>();
        List<double[]> hw = new ArrayList<>();
        for (Serie s : series) {
            double[] y = s.y();
            reales.add(Arrays.copyOfRange(y, y.length - 28, y.length));
            hw.add(Pronostico.entrenar(Pronostico.HOLT_WINTERS, Arrays.copyOfRange(y, y.length - 84, y.length - 28), 28).pronostico());
        }
        double errorHw = ModeloML.wapeGlobal(Map.of(1, reales.get(0), 2, reales.get(1), 3, reales.get(2)),
                Map.of(1, hw.get(0), 2, hw.get(1), 3, hw.get(2)));
        assertTrue(prueba.errorGlobal() < 0.08, "error del modelo: " + prueba.errorGlobal());
        assertTrue(prueba.errorGlobal() < errorHw, "modelo " + prueba.errorGlobal() + " vs Holt-Winters " + errorHw);
    }

    @Test
    void aprendioQueElDiaDePagoImporta() {
        Map<String, Double> imp = ModeloML.importancia(ModeloML.entrenar(series()));
        assertEquals(100, imp.values().stream().mapToDouble(Double::doubleValue).sum(), 0.01);
        assertTrue(imp.get("dia_pago") > 5, "importancia del día de pago: " + imp);
        assertTrue(imp.get("dia_semana") > 5, "importancia del día de la semana: " + imp);
    }

    @Test
    void elModeloGuardadoPredicePorIgualAlCargarlo() {
        GradientTreeBoost modelo = ModeloML.entrenar(series());
        GradientTreeBoost cargado = ModeloML.cargar(ModeloML.serializar(modelo));
        Serie s = series().get(0);
        assertArrayEquals(ModeloML.pronosticar(modelo, s, 14), ModeloML.pronosticar(cargado, s, 14), 1e-12);
    }

    @Test
    void elDatasetTieneUnaFilaPorInsumoYDiaConHistoria() {
        List<double[]> filas = ModeloML.dataset(series());
        assertEquals(3 * (400 - ModeloML.VENTANA), filas.size());
        assertEquals(ModeloML.COLUMNAS.length, filas.get(0).length);
        assertNull(ModeloML.variables(1, INICIO, new double[40], 10, 0)); // menos de 28 días de historia
        assertNull(ModeloML.variables(1, INICIO, new double[40], 30, 0)); // sin consumo
    }

    /** Personas con reserva al azar (0 a 40) cada día; el consumo sube 1 % por persona sobre 20. */
    private static Map<LocalDate, Integer> reservas(int dias) {
        SplittableRandom azar = new SplittableRandom(99);
        Map<LocalDate, Integer> m = new HashMap<>();
        for (int t = 0; t < dias + 30; t++) {
            m.put(INICIO.plusDays(t), azar.nextInt(41));
        }
        return m;
    }

    private static List<Serie> seriesConReservas() {
        Map<LocalDate, Integer> r = reservas(400);
        List<Serie> l = new ArrayList<>();
        for (Serie s : series()) {
            double[] y = s.y().clone();
            for (int t = 0; t < y.length; t++) {
                y[t] *= 1 + 0.01 * (r.get(INICIO.plusDays(t)) - 20);
            }
            l.add(new Serie(s.insumoId(), INICIO, y, r));
        }
        return l;
    }

    @Test
    void aprendeDeLasReservasYLeGanaAHoltWinters() {
        List<Serie> series = seriesConReservas();
        Map<String, Double> imp = ModeloML.importancia(ModeloML.entrenar(series));
        assertTrue(imp.get("personas_reservadas") > 10, "importancia de las reservas: " + imp);

        Prueba prueba = ModeloML.probar(ModeloML.entrenar(ModeloML.recortar(series, 7)), series, 7);
        Map<Integer, double[]> real = new HashMap<>();
        Map<Integer, double[]> hw = new HashMap<>();
        for (Serie s : series) {
            double[] y = s.y();
            real.put(s.insumoId(), Arrays.copyOfRange(y, y.length - 7, y.length));
            hw.put(s.insumoId(), Pronostico.entrenar(Pronostico.HOLT_WINTERS, Arrays.copyOfRange(y, y.length - 63, y.length - 7), 7).pronostico());
        }
        double errorHw = ModeloML.wapeGlobal(real, hw);
        assertTrue(prueba.errorGlobal() < errorHw * 0.8, "modelo " + prueba.errorGlobal() + " vs Holt-Winters " + errorHw);
    }

    @Test
    void lejosEnElFuturoUsaLasReservasTipicasDelDia() {
        Map<LocalDate, Integer> r = new HashMap<>();
        LocalDate corte = INICIO.plusDays(100);
        for (int k = 1; k <= 4; k++) {
            r.put(corte.minusWeeks(k), 10 * k); // mismo día de la semana: 10, 20, 30, 40
        }
        r.put(corte.plusWeeks(2), 500); // reserva lejana: todavía no se toma en cuenta
        Serie s = new Serie(1, INICIO, new double[100], r);
        assertEquals(25, ModeloML.personasTipicas(s, 100, corte.plusWeeks(2)), 1e-9);
    }

    @Test
    void laValidacionPorCortesEligeLaCombinacionDeMenorError() {
        List<Serie> series = seriesConReservas();
        ModeloML.Validacion v = ModeloML.validar(series, ModeloML.CANDIDATOS, 3, 14);
        assertEquals(3, v.cortes().size());
        assertEquals(ModeloML.CANDIDATOS.size(), v.busqueda().size());
        double minimo = v.busqueda().stream().mapToDouble(ModeloML.Busqueda::error).min().orElseThrow();
        assertEquals(minimo, v.error(), 1e-12);
        assertEquals(1, v.busqueda().stream().filter(ModeloML.Busqueda::elegida).count());
        // Los cortes son bloques distintos y el último termina en el último día de la serie.
        assertArrayEquals(Arrays.copyOfRange(series.get(0).y(), 386, 400), v.ultimo().real().get(1), 1e-12);
        assertArrayEquals(Arrays.copyOfRange(series.get(0).y(), 358, 372), v.cortes().get(0).real().get(1), 1e-12);
        // Entrenar en paralelo no cambia el resultado.
        assertEquals(v.error(), ModeloML.validar(series, ModeloML.CANDIDATOS, 3, 14).error(), 1e-12);
    }

    @Test
    void calendarioPeruano() {
        assertTrue(Calendario.esFeriado(LocalDate.of(2026, 7, 28)));
        assertTrue(Calendario.esFeriado(LocalDate.of(2026, 4, 3)));  // Viernes Santo 2026
        assertTrue(Calendario.esFeriado(LocalDate.of(2026, 4, 2)));  // Jueves Santo 2026
        assertFalse(Calendario.esFeriado(LocalDate.of(2026, 4, 5))); // Domingo de Pascua no es feriado
        assertTrue(Calendario.esDiaDePago(LocalDate.of(2026, 2, 28)));
        assertTrue(Calendario.esDiaDePago(LocalDate.of(2026, 3, 15)));
        assertFalse(Calendario.esDiaDePago(LocalDate.of(2026, 3, 20)));
    }
}
