package com.calsoft.repositorio;

import com.calsoft.modelo.OrdenCompra;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrdenCompraRepository extends JpaRepository<OrdenCompra, Integer> {

    List<OrdenCompra> findAllByOrderByIdDesc();

    List<OrdenCompra> findByEstadoOrderByIdDesc(String estado);

    /** Página de órdenes, opcionalmente de un estado (null = todas). */
    @Query("SELECT o FROM OrdenCompra o WHERE (:estado IS NULL OR o.estado = :estado)")
    Page<OrdenCompra> buscar(@Param("estado") String estado, Pageable pagina);

    Optional<OrdenCompra> findByCodigo(String codigo);

    /** La orden activa generada desde una alerta (para enlazarla en la pantalla de alertas). */
    Optional<OrdenCompra> findFirstByAlertaIdAndEstadoNotOrderByIdDesc(Integer alertaId, String estado);

    long countByEstadoIn(List<String> estados);
}
