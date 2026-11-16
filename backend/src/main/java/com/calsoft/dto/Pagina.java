package com.calsoft.dto;

import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Una página de resultados (paginación en el servidor).
 * La base de datos solo lee las filas de la página pedida (LIMIT / OFFSET).
 */
public record Pagina<T>(List<T> contenido, int pagina, int tamano, long totalElementos, int totalPaginas) {

    public static final int TAMANO_MAXIMO = 100;

    public static <T> Pagina<T> de(Page<T> p) {
        return new Pagina<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
    }

    /** Pide la página (desde 0) con un tamaño entre 1 y TAMANO_MAXIMO. */
    public static Pageable pedir(int pagina, int tamano, Sort orden) {
        return PageRequest.of(Math.max(pagina, 0), Math.min(Math.max(tamano, 1), TAMANO_MAXIMO), orden);
    }
}
