package com.calsoft.controlador;

import com.calsoft.dto.Dtos.EstadoRequest;
import com.calsoft.dto.Dtos.Mensaje;
import com.calsoft.dto.Dtos.PedidoRequest;
import com.calsoft.dto.Pagina;
import com.calsoft.error.NoEncontradoException;
import com.calsoft.error.ValidacionException;
import com.calsoft.modelo.Pedido;
import com.calsoft.repositorio.PedidoRepository;
import com.calsoft.seguridad.UsuarioActual;
import com.calsoft.servicio.InventarioService;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * POS: pedidos (ventas). Al registrar un pedido se descuentan sus insumos según la receta (HU-03).
 * La vista de Cocina usa GET ?activos=true y PATCH .../estado.
 */
@RestController
@RequestMapping("/api/pedidos")
public class PedidoController {

    private final PedidoRepository pedidoRepo;
    private final InventarioService inventario;

    public PedidoController(PedidoRepository pedidoRepo, InventarioService inventario) {
        this.pedidoRepo = pedidoRepo;
        this.inventario = inventario;
    }

    @GetMapping
    public List<Pedido> listar(@RequestParam(defaultValue = "false") boolean activos) {
        return activos
                ? pedidoRepo.findByEstadoInOrderByIdAsc(List.of("Pendiente", "En cocina"))
                : pedidoRepo.findAllByOrderByIdAsc();
    }

    /** Paginación en el servidor, los más recientes primero; estado y mesero son opcionales. */
    @GetMapping("/pagina")
    public Pagina<Pedido> pagina(@RequestParam(required = false) String estado,
                                 @RequestParam(required = false) String mesero,
                                 @RequestParam(defaultValue = "0") int pagina,
                                 @RequestParam(defaultValue = "10") int tamano) {
        return Pagina.de(pedidoRepo.buscar(vacioANull(estado), vacioANull(mesero),
                Pagina.pedir(pagina, tamano, Sort.by(Sort.Direction.DESC, "id"))));
    }

    /** Conteo por estado y meseros, sobre todos los pedidos (para las tarjetas y el filtro). */
    @GetMapping("/resumen")
    public Map<String, Object> resumen() {
        Map<String, Long> porEstado = new LinkedHashMap<>();
        Pedido.ESTADOS.forEach(e -> porEstado.put(e, 0L));
        porEstado.put(Pedido.ANULADO, 0L);
        pedidoRepo.contarPorEstado().forEach(f -> porEstado.put((String) f[0], (Long) f[1]));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("porEstado", porEstado);
        r.put("meseros", pedidoRepo.meseros());
        return r;
    }

    private static String vacioANull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Mensaje crear(@Valid @RequestBody PedidoRequest r) {
        Pedido p = new Pedido();
        p.setCliente(r.cliente().trim());
        p.setMesero(r.mesero().trim());
        p.setMesa(r.mesa());
        p.setEstado(estado(r));
        p.setCreadoPor(UsuarioActual.nombre());
        return new Mensaje("Pedido registrado. " + inventario.registrarPedido(p, r.detalles(), UsuarioActual.nombre()));
    }

    /** Cambia los platos de un pedido no entregado; el stock se recalcula. */
    @PutMapping("/{id}")
    public Mensaje actualizar(@PathVariable Integer id, @Valid @RequestBody PedidoRequest r) {
        return new Mensaje("Pedido actualizado. "
                + inventario.actualizarPedido(id, r, estado(r), UsuarioActual.nombre()));
    }

    private static String estado(PedidoRequest r) {
        String estado = r.estado() == null || r.estado().isBlank() ? "Pendiente" : r.estado();
        if (!Pedido.ESTADOS.contains(estado)) {
            throw new ValidacionException("Estado inválido");
        }
        return estado;
    }

    /** Sin estado en el cuerpo pasa al siguiente del ciclo; con estado, lo fija. */
    @PatchMapping("/{id}/estado")
    @Transactional
    public Pedido cambiarEstado(@PathVariable Integer id, @RequestBody(required = false) EstadoRequest r) {
        Pedido p = pedidoRepo.findById(id).orElseThrow(() -> new NoEncontradoException("Pedido no encontrado"));
        if (Pedido.ANULADO.equals(p.getEstado())) {
            throw new ValidacionException("El pedido está anulado: no se puede cambiar su estado");
        }
        String nuevo = r == null ? Pedido.siguienteEstado(p.getEstado()) : r.estado();
        if (!Pedido.ESTADOS.contains(nuevo)) {
            throw new ValidacionException("Estado inválido");
        }
        p.setEstado(nuevo);
        return p;
    }

    /** Los pedidos no se borran: se anulan y sus insumos vuelven al stock con registro en el kardex. */
    @PostMapping("/{id}/anular")
    public Mensaje anular(@PathVariable Integer id) {
        return new Mensaje("Pedido anulado. " + inventario.anularPedido(id, UsuarioActual.nombre()));
    }
}
