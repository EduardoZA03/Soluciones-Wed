package com.calsoft.repositorio;

import com.calsoft.modelo.Auditoria;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Lectura de la auditoría (la escribe el trigger de la base). */
public interface AuditoriaRepository extends JpaRepository<Auditoria, Integer> {

    @Query("SELECT a FROM Auditoria a WHERE (:tabla IS NULL OR a.tabla = :tabla) "
            + "AND (:registroId IS NULL OR a.registroId = :registroId)")
    Page<Auditoria> buscar(@Param("tabla") String tabla, @Param("registroId") Integer registroId, Pageable pagina);
}
