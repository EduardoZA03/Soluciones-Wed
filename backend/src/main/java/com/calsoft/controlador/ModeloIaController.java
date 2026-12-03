package com.calsoft.controlador;

import com.calsoft.seguridad.UsuarioActual;
import com.calsoft.servicio.ModeloIaService;
import com.calsoft.servicio.ModeloIaService.Resumen;
import com.calsoft.servicio.ModeloIaService.VersionModelo;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Modelo de machine learning de la predicción: versiones, reentrenamiento y dataset (solo Administrador). */
@RestController
@RequestMapping("/api/prediccion/modelo")
public class ModeloIaController {

    private final ModeloIaService modeloIa;

    public ModeloIaController(ModeloIaService modeloIa) {
        this.modeloIa = modeloIa;
    }

    /** Modelo activo, importancia de las variables, error por insumo y versiones. */
    @GetMapping
    public Resumen resumen() {
        return modeloIa.resumen();
    }

    /** Entrena una versión nueva con los datos de hoy; se activa solo si no empeora. */
    @PostMapping("/entrenar")
    public VersionModelo entrenar() {
        return modeloIa.entrenar("Manual", UsuarioActual.nombre());
    }

    /** Dataset de entrenamiento en CSV. */
    @GetMapping("/dataset")
    public ResponseEntity<byte[]> dataset() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"calsoft_dataset_" + LocalDate.now() + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(modeloIa.datasetCsv().getBytes(StandardCharsets.UTF_8));
    }
}
