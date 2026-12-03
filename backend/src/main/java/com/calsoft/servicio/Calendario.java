package com.calsoft.servicio;

import java.time.LocalDate;
import java.time.MonthDay;
import java.util.Set;

/** Días especiales del calendario peruano que cambian el consumo del restaurante. */
public final class Calendario {

    /** Feriados nacionales de fecha fija. */
    private static final Set<MonthDay> FERIADOS = Set.of(
            MonthDay.of(1, 1), MonthDay.of(5, 1), MonthDay.of(6, 7), MonthDay.of(6, 29), MonthDay.of(7, 23),
            MonthDay.of(7, 28), MonthDay.of(7, 29), MonthDay.of(8, 6), MonthDay.of(8, 30), MonthDay.of(10, 8),
            MonthDay.of(11, 1), MonthDay.of(12, 8), MonthDay.of(12, 9), MonthDay.of(12, 25));

    private Calendario() {
    }

    /** Feriado nacional: fecha fija, Jueves Santo o Viernes Santo. */
    public static boolean esFeriado(LocalDate d) {
        if (FERIADOS.contains(MonthDay.from(d))) {
            return true;
        }
        LocalDate pascua = pascua(d.getYear());
        return d.equals(pascua.minusDays(3)) || d.equals(pascua.minusDays(2));
    }

    /** Quincena o fin de mes, y el día siguiente: la gente cobra y sale a comer. */
    public static boolean esDiaDePago(LocalDate d) {
        int dia = d.getDayOfMonth();
        return dia == 15 || dia == 16 || dia == 1 || dia == d.lengthOfMonth();
    }

    /** Domingo de Pascua (algoritmo de Meeus/Jones/Butcher, calendario gregoriano). */
    static LocalDate pascua(int anio) {
        int a = anio % 19;
        int b = anio / 100;
        int c = anio % 100;
        int d = b / 4;
        int e = b % 4;
        int f = (b + 8) / 25;
        int g = (b - f + 1) / 3;
        int h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4;
        int k = c % 4;
        int l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int mes = (h + l - 7 * m + 114) / 31;
        int dia = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(anio, mes, dia);
    }
}
