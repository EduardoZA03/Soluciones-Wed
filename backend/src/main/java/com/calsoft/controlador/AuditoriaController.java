package com.calsoft.controlador;

import com.calsoft.dto.Pagina;
import com.calsoft.modelo.Auditoria;
import com.calsoft.servicio.AuditoriaService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Consulta de la auditoría de tablas maestras (solo Administrador). */
@RestController
@RequestMapping("/api/auditoria")
public class AuditoriaController {

    private final AuditoriaService servicio;

    public AuditoriaController(AuditoriaService servicio) {
        this.servicio = servicio;
    }

    @GetMapping("/pagina")
    public Pagina<Auditoria> pagina(@RequestParam(required = false) String tabla,
                                    @RequestParam(required = false) Integer registroId,
                                    @RequestParam(defaultValue = "0") int pagina,
                                    @RequestParam(defaultValue = "15") int tamano) {
        return servicio.pagina(tabla, registroId, pagina, tamano);
    }
}
