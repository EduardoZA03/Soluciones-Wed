package com.calsoft.repositorio;

import com.calsoft.modelo.Movimiento;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Kardex. */
public interface MovimientoRepository extends JpaRepository<Movimiento, Integer> {

    @Query("SELECT m FROM Movimiento m ORDER BY m.creadoEn DESC, m.id DESC")
    List<Movimiento> ultimos(Pageable pagina);

    @Query("SELECT m FROM Movimiento m WHERE m.insumo.id = ?1 ORDER BY m.creadoEn DESC, m.id DESC")
    List<Movimiento> ultimosDeInsumo(Integer insumoId, Pageable pagina);

    /** Página del kardex con filtros opcionales por insumo y tipo (null = sin filtro). */
    @Query("SELECT m FROM Movimiento m WHERE (:insumoId IS NULL OR m.insumo.id = :insumoId) "
            + "AND (:tipo IS NULL OR m.tipo = :tipo)")
    Page<Movimiento> buscar(@Param("insumoId") Integer insumoId, @Param("tipo") String tipo, Pageable pagina);

    /** Salidas netas por insumo de una referencia (p. ej. PED-5): filas {insumo, cantidad}. */
    @Query("SELECT m.insumo, SUM(m.cantidad) FROM Movimiento m WHERE m.tipo = 'SALIDA' AND m.referencia = ?1 "
            + "GROUP BY m.insumo")
    List<Object[]> salidasPorInsumo(String referencia);
}
