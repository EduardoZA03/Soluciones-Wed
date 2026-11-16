package com.calsoft.modelo;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Registro de auditoría de las tablas maestras. Lo escribe el trigger auditar_cambios() de la base;
 * la aplicación solo lo lee.
 */
@Entity
@Table(name = "auditoria")
@Immutable
@Getter
@NoArgsConstructor
public class Auditoria {

    @Id
    private Integer id;

    private String tabla;

    @Column(name = "registro_id")
    private Integer registroId;

    /** Nombre del registro al momento del cambio. */
    private String registro;

    /** Crear, Modificar o Eliminar. */
    private String accion;

    /** Valores anteriores (al modificar, solo los campos que cambiaron). */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> antes;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> despues;

    private String usuario;

    @Column(name = "creado_en")
    private OffsetDateTime creadoEn;
}
