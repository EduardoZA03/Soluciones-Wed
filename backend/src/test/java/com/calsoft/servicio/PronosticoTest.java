package com.calsoft.servicio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.calsoft.servicio.Pronostico.Ajuste;
import com.calsoft.servicio.Pronostico.Evaluacion;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Pruebas del módulo de IA con series cuyo patrón conocemos de antemano. */
class PronosticoTest {

    /** 56 días: 10 de base, el doble viernes a domingo (posiciones 4, 5 y 6 de cada semana) y ruido. */
    private static double[] serieSemanal(double tendenciaDiaria, long semilla) {
        Random azar = new Random(semilla);
        double[] y = new double[56];
        for (int t = 0; t < y.length; t++) {
            double base = 10 + tendenciaDiaria * t;
            y[t] = Math.max(0, base * (t % 7 >= 4 ? 2.0 : 1.0) + azar.nextGaussian());
        }
        return y;
    }

    @Test
    void conPatronSemanalLaIaLeGanaAlPromedio() {
        List<Evaluacion> ranking = Pronostico.evaluar(serieSemanal(0, 1), 14);
        Evaluacion ganador = ranking.get(0);
        double promedio = ranking.stream().filter(e -> e.modelo().equals(Pronostico.PROMEDIO)).findFirst().get().error();
        assertNotEquals(Pronostico.PROMEDIO, ganador.modelo());
        assertTrue(ganador.error() < promedio / 2, "error " + ganador.error() + " vs promedio " + promedio);
        assertTrue(ganador.error() < 0.15, "el patrón semanal es claro: el error debe ser bajo");
    }

    @Test
    void holtWintersAprendeLosFinesDeSemana() {
        Ajuste a = Pronostico.entrenar(Pronostico.HOLT_WINTERS, serieSemanal(0, 2), 7);
        // La serie empieza en la posición 0; el día 56 vuelve a ser posición 0 (día de semana).
        double semana = a.pronostico()[0] + a.pronostico()[1] + a.pronostico()[2] + a.pronostico()[3];
        double finde = a.pronostico()[4] + a.pronostico()[5] + a.pronostico()[6];
        assertEquals(40, semana, 4);
        assertEquals(60, finde, 6);
        assertTrue(a.parametros().startsWith("α="), a.parametros());
    }

    @Test
    void conTendenciaElPronosticoSube() {
        Ajuste a = Pronostico.entrenar(Pronostico.HOLT_WINTERS, serieSemanal(0.3, 3), 14);
        assertTrue(a.pronostico()[7] > a.pronostico()[0], Arrays.toString(a.pronostico()));
    }

    @Test
    void sinConsumoPronosticaCero() {
        double[] ceros = new double[56];
        for (Evaluacion e : Pronostico.evaluar(ceros, 14)) {
            assertEquals(0, e.error());
        }
        assertEquals(0, Arrays.stream(Pronostico.entrenar(Pronostico.HOLT_WINTERS, ceros, 30).pronostico()).sum());
    }

    @Test
    void wapeYDesviacion() {
        assertEquals(0.25, Pronostico.wape(new double[] {10, 10}, new double[] {5, 10}), 1e-9);
        assertEquals(1.0, Pronostico.wape(new double[] {0, 0}, new double[] {1, 0}), 1e-9);
        assertEquals(Math.sqrt(12.5), Pronostico.desviacion(new double[] {5, 0}), 1e-9);
    }
}
