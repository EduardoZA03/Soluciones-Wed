package com.calsoft.seguridad;

import com.calsoft.repositorio.UsuarioRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Lee la cabecera "Authorization: Bearer &lt;token&gt;" de cada petición.
 * Si el token es válido, registra al usuario y su rol para Spring Security.
 * Si además está por vencer, devuelve uno nuevo en la cabecera X-Token-Renovado
 * (renovación automática mientras el usuario trabaja).
 */
@Component
public class JwtFiltro extends OncePerRequestFilter {

    public static final String CABECERA_RENOVADO = "X-Token-Renovado";

    private final JwtService jwtService;
    private final UsuarioRepository usuarioRepo;

    public JwtFiltro(JwtService jwtService, UsuarioRepository usuarioRepo) {
        this.jwtService = jwtService;
        this.usuarioRepo = usuarioRepo;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        String cabecera = req.getHeader("Authorization");
        if (cabecera != null && cabecera.startsWith("Bearer ")) {
            Claims datos = jwtService.validar(cabecera.substring(7));
            if (datos != null) {
                String rol = datos.get("rol", String.class);
                var auth = new UsernamePasswordAuthenticationToken(
                        datos.getSubject(), null, List.of(new SimpleGrantedAuthority(rol)));
                auth.setDetails(datos.get("id", Integer.class));
                SecurityContextHolder.getContext().setAuthentication(auth);
                if (jwtService.porVencer(datos)) {
                    // Se lee el usuario de la base: si lo eliminaron no se renueva, y si cambió su rol el token nuevo lo refleja.
                    usuarioRepo.findById(datos.get("id", Integer.class))
                            .ifPresent(u -> resp.setHeader(CABECERA_RENOVADO, jwtService.generar(u)));
                }
            }
        }
        chain.doFilter(req, resp);
    }
}
