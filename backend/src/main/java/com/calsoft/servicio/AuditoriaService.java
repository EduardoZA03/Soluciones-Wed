package com.calsoft.servicio;

import com.calsoft.dto.Pagina;
import com.calsoft.modelo.Auditoria;
import com.calsoft.repositorio.AuditoriaRepository;
import com.calsoft.seguridad.UsuarioActual;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Auditoría de las tablas maestras (inventario, proveedores, categorías). El registro lo hace el
 * trigger auditar_cambios() de PostgreSQL; aquí solo se le dice quién es el usuario y se consulta.
 */
@Service
public class AuditoriaService {

    private final JdbcTemplate jdbc;
    private final AuditoriaRepository repo;

    public AuditoriaService(JdbcTemplate jdbc, AuditoriaRepository repo) {
        this.jdbc = jdbc;
        this.repo = repo;
    }

    /**
     * Pasa a la base el usuario que hace el cambio, solo para la transacción actual
     * (set_config con is_local = true). Se llama al inicio de cada método @Transactional que
     * modifica una tabla maestra; el trigger lo lee con current_setting('calsoft.usuario').
     */
    public void registrarUsuario() {
        jdbc.queryForObject("SELECT set_config('calsoft.usuario', ?, true)", String.class, UsuarioActual.nombre());
    }

    /** Página de la auditoría, lo más reciente primero; tabla y registro son opcionales. */
    public Pagina<Auditoria> pagina(String tabla, Integer registroId, int pagina, int tamano) {
        String t = tabla == null || tabla.isBlank() ? null : tabla.trim();
        return Pagina.de(repo.buscar(t, registroId,
                Pagina.pedir(pagina, tamano, Sort.by(Sort.Direction.DESC, "creadoEn", "id"))));
    }
}
