package com.calsoft.repositorio;

import com.calsoft.modelo.Insumo;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** CRUD de insumos y operaciones atómicas de stock. */
public interface InsumoRepository extends JpaRepository<Insumo, Integer> {

    List<Insumo> findAllByOrderByNombreAsc();

    /**
     * Página de insumos con búsqueda y filtros. El estado se calcula igual que Insumo.getEstado():
     * Vencido, Por vencer (hasta limite), Bajo stock u OK. q llega en minúsculas ('' = sin búsqueda).
     */
    @Query("SELECT i FROM Insumo i LEFT JOIN i.categoria c WHERE "
            + "(:q = '' OR LOWER(i.nombre) LIKE CONCAT('%', :q, '%')) "
            + "AND (:categoriaId IS NULL OR c.id = :categoriaId) "
            + "AND (:estado = '' "
            + "  OR (:estado = 'Vencido' AND i.fechaVencimiento < :hoy) "
            + "  OR (:estado = 'Por vencer' AND i.fechaVencimiento >= :hoy AND i.fechaVencimiento <= :limite) "
            + "  OR (:estado = 'Bajo stock' AND (i.fechaVencimiento IS NULL OR i.fechaVencimiento > :limite) "
            + "      AND i.stock <= i.stockMinimo) "
            + "  OR (:estado = 'OK' AND (i.fechaVencimiento IS NULL OR i.fechaVencimiento > :limite) "
            + "      AND i.stock > i.stockMinimo))")
    Page<Insumo> buscar(@Param("q") String q, @Param("categoriaId") Integer categoriaId, @Param("estado") String estado,
                        @Param("hoy") LocalDate hoy, @Param("limite") LocalDate limite, Pageable pagina);

    /** Totales para las tarjetas: cantidad, bajo stock, por vencer o vencidos, valor del inventario. */
    @Query("SELECT COUNT(i), "
            + "COALESCE(SUM(CASE WHEN i.stock <= i.stockMinimo THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(CASE WHEN i.fechaVencimiento <= :limite THEN 1 ELSE 0 END), 0), "
            + "COALESCE(SUM(i.stock * i.precio), 0) FROM Insumo i")
    List<Object[]> resumen(@Param("limite") LocalDate limite);

    Optional<Insumo> findFirstByNombre(String nombre);

    @Query("SELECT COUNT(o) FROM OrdenItem o WHERE o.insumo.id = ?1")
    long contarEnOrdenes(Integer insumoId);

    /**
     * Suma (o resta, si delta es negativo) al stock sin dejarlo en negativo.
     * Se hace en una sola sentencia UPDATE para que dos ventas simultáneas no
     * se pisen. Devuelve 0 si no alcanza el stock.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Insumo i SET i.stock = i.stock + ?2 WHERE i.id = ?1 AND i.stock + ?2 >= 0")
    int sumarStock(Integer id, BigDecimal delta);

    /** Stock actual leído directo de la BD (después de un sumarStock). */
    @Query("SELECT i.stock FROM Insumo i WHERE i.id = ?1")
    BigDecimal stockActual(Integer id);
}
