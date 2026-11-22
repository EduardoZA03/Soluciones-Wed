package com.calsoft.seguridad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.calsoft.modelo.Usuario;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

/** Pruebas del token de sesión: firma, vencimiento y renovación. */
class JwtServiceTest {

    private static final String SECRETO = "clave-de-prueba-con-mas-de-32-caracteres";

    private static Usuario usuario() {
        Usuario u = new Usuario();
        u.setId(7);
        u.setUsuario("almacen1");
        u.setRol("Almacén");
        return u;
    }

    @Test
    void elTokenLlevaUsuarioIdYRol() {
        JwtService jwt = new JwtService(SECRETO, 30, 10);
        Claims datos = jwt.validar(jwt.generar(usuario()));
        assertNotNull(datos);
        assertEquals("almacen1", datos.getSubject());
        assertEquals(7, datos.get("id", Integer.class));
        assertEquals("Almacén", datos.get("rol", String.class));
    }

    @Test
    void unTokenAlteradoOFirmadoConOtraClaveNoSirve() {
        JwtService jwt = new JwtService(SECRETO, 30, 10);
        String token = jwt.generar(usuario());
        String alterado = token.substring(0, token.length() - 2) + (token.endsWith("A") ? "BB" : "AA");
        assertNull(jwt.validar(alterado));
        JwtService otro = new JwtService("otra-clave-distinta-con-mas-de-32-caracteres", 30, 10);
        assertNull(otro.validar(token));
        assertNull(jwt.validar("no-es-un-token"));
    }

    @Test
    void unTokenVencidoNoSirve() {
        JwtService jwt = new JwtService(SECRETO, 0, 10); // vence al crearse
        assertNull(jwt.validar(jwt.generar(usuario())));
    }

    @Test
    void seRenuevaSoloCuandoQuedaPoco() {
        JwtService recien = new JwtService(SECRETO, 30, 10);
        assertFalse(recien.porVencer(recien.validar(recien.generar(usuario()))));
        JwtService corto = new JwtService(SECRETO, 5, 10); // le quedan 5 minutos: menos que el margen de 10
        assertTrue(corto.porVencer(corto.validar(corto.generar(usuario()))));
    }

    @Test
    void exigeUnaClaveLarga() {
        assertThrows(IllegalStateException.class, () -> new JwtService("corta", 30, 10));
    }
}
