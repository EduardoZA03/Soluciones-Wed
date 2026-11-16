package com.calsoft.repositorio;

import com.calsoft.modelo.Pedido;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PedidoRepository extends JpaRepository<Pedido, Integer> {

    List<Pedido> findAllByOrderByIdAsc();

    List<Pedido> findTop5ByOrderByIdDesc();

    List<Pedido> findByEstadoInOrderByIdAsc(List<String> estados);

    /** Página de pedidos con filtros opcionales (null = sin filtro). */
    @Query("SELECT p FROM Pedido p WHERE (:estado IS NULL OR p.estado = :estado) "
            + "AND (:mesero IS NULL OR p.mesero = :mesero)")
    Page<Pedido> buscar(@Param("estado") String estado, @Param("mesero") String mesero, Pageable pagina);

    @Query("SELECT p.estado, COUNT(p) FROM Pedido p GROUP BY p.estado")
    List<Object[]> contarPorEstado();

    @Query("SELECT DISTINCT p.mesero FROM Pedido p ORDER BY p.mesero")
    List<String> meseros();
}
