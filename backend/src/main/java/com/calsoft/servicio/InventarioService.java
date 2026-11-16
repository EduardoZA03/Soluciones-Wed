package com.calsoft.servicio;

import com.calsoft.dto.Dtos.DetallePedidoRequest;
import com.calsoft.dto.Dtos.InsumoRequest;
import com.calsoft.dto.Dtos.PedidoRequest;
import com.calsoft.dto.Pagina;
import com.calsoft.error.NoEncontradoException;
import com.calsoft.error.ValidacionException;
import com.calsoft.modelo.Categoria;
import com.calsoft.modelo.Insumo;
import com.calsoft.modelo.Movimiento;
import com.calsoft.modelo.Pedido;
import com.calsoft.modelo.PedidoDetalle;
import com.calsoft.modelo.Plato;
import com.calsoft.modelo.RecetaItem;
import com.calsoft.repositorio.CategoriaRepository;
import com.calsoft.repositorio.InsumoRepository;
import com.calsoft.repositorio.MovimientoRepository;
import com.calsoft.repositorio.PedidoRepository;
import com.calsoft.repositorio.PlatoRepository;
import com.calsoft.repositorio.ProveedorRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Tabla maestra Insumos y reglas del stock. Todo cambio de stock pasa por aquí para que:
 *  1) quede registrado en el kardex (movimientos),
 *  2) se generen o cierren las alertas de stock mínimo,
 *  3) se haga en una sola transacción.
 */
@Service
public class InventarioService {

    private final InsumoRepository insumoRepo;
    private final CategoriaRepository categoriaRepo;
    private final ProveedorRepository proveedorRepo;
    private final MovimientoRepository movimientoRepo;
    private final PlatoRepository platoRepo;
    private final PedidoRepository pedidoRepo;
    private final AlertaService alertas;
    private final AuditoriaService auditoria;

    public InventarioService(InsumoRepository insumoRepo, CategoriaRepository categoriaRepo,
            ProveedorRepository proveedorRepo, MovimientoRepository movimientoRepo, PlatoRepository platoRepo,
            PedidoRepository pedidoRepo, AlertaService alertas, AuditoriaService auditoria) {
        this.insumoRepo = insumoRepo;
        this.categoriaRepo = categoriaRepo;
        this.proveedorRepo = proveedorRepo;
        this.movimientoRepo = movimientoRepo;
        this.platoRepo = platoRepo;
        this.pedidoRepo = pedidoRepo;
        this.alertas = alertas;
        this.auditoria = auditoria;
    }

    // ---------- CRUD de insumos (HU-02) ----------

    /** Lista con búsqueda por nombre y filtros por categoría y estado. */
    @Transactional
    public List<Insumo> listar(String texto, Integer categoriaId, String estado) {
        alertas.evaluarTodo();
        String q = texto == null ? "" : texto.trim().toLowerCase(Locale.ROOT);
        return insumoRepo.findAllByOrderByNombreAsc().stream()
                .filter(i -> q.isEmpty() || i.getNombre().toLowerCase(Locale.ROOT).contains(q))
                .filter(i -> categoriaId == null || (i.getCategoria() != null && categoriaId.equals(i.getCategoria().getId())))
                .filter(i -> estado == null || estado.isBlank() || estado.equals(i.getEstado()))
                .toList();
    }

    /** Página de insumos con búsqueda y filtros resueltos en la base de datos. */
    public Pagina<Insumo> paginaInsumos(String texto, Integer categoriaId, String estado, int pagina, int tamano) {
        alertas.evaluarTodo();
        String q = texto == null ? "" : texto.trim().toLowerCase(Locale.ROOT);
        LocalDate hoy = LocalDate.now();
        return Pagina.de(insumoRepo.buscar(q, categoriaId, estado == null ? "" : estado.trim(), hoy,
                hoy.plusDays(Insumo.DIAS_AVISO_VENCIMIENTO), Pagina.pedir(pagina, tamano, Sort.by("nombre"))));
    }

    /** Totales de las tarjetas de Insumos (sobre todo el inventario, no solo la página). */
    public Map<String, Object> resumenInsumos() {
        Object[] r = insumoRepo.resumen(LocalDate.now().plusDays(Insumo.DIAS_AVISO_VENCIMIENTO)).get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("total", r[0]);
        m.put("bajoStock", r[1]);
        m.put("porVencer", r[2]);
        m.put("valorTotal", r[3]);
        return m;
    }

    public Insumo buscar(Integer id) {
        return insumoRepo.findById(id).orElseThrow(() -> new NoEncontradoException("Insumo no encontrado"));
    }

    /** Crea el insumo; si trae stock, lo registra como entrada inicial en el kardex. */
    @Transactional
    public Insumo crear(InsumoRequest r, String usuario) {
        auditoria.registrarUsuario();
        Insumo i = new Insumo();
        copiar(r, i);
        i.setStock(r.stock() == null ? BigDecimal.ZERO : r.stock());
        insumoRepo.save(i);
        if (i.getStock().signum() > 0) {
            movimientoRepo.save(new Movimiento(i, "ENTRADA", i.getStock(), i.getStock(), "Stock inicial", null, usuario));
        }
        insumoRepo.flush();
        alertas.evaluarStock(i.getId());
        alertas.evaluarVencimientos();
        return i;
    }

    /** Actualiza los datos del insumo. El stock NO cambia aquí: solo con movimientos (kardex). */
    @Transactional
    public Insumo actualizar(Integer id, InsumoRequest r) {
        auditoria.registrarUsuario();
        Insumo i = buscar(id);
        copiar(r, i);
        insumoRepo.flush();
        alertas.evaluarStock(id);
        alertas.evaluarVencimientos();
        return i;
    }

    @Transactional
    public void eliminar(Integer id) {
        auditoria.registrarUsuario();
        Insumo i = buscar(id);
        if (insumoRepo.contarEnOrdenes(id) > 0) {
            throw new ValidacionException("No se puede eliminar \"" + i.getNombre()
                    + "\": está en órdenes de compra. Puedes dejar su stock en 0.");
        }
        insumoRepo.delete(i);
    }

    private void copiar(InsumoRequest r, Insumo i) {
        Categoria c = categoriaRepo.findById(r.categoriaId())
                .orElseThrow(() -> new ValidacionException("La categoría elegida no existe"));
        i.setNombre(r.nombre().trim());
        i.setCategoria(c);
        i.setUnidad(r.unidad().trim());
        i.setStockMinimo(r.stockMinimo());
        i.setPrecio(r.precio());
        i.setFechaVencimiento(r.fechaVencimiento());
        i.setProveedor(r.proveedorId() == null ? null : proveedorRepo.findById(r.proveedorId())
                .orElseThrow(() -> new ValidacionException("El proveedor elegido no existe")));
    }

    // ---------- Movimientos y kardex ----------

    /** Página del kardex, lo más reciente primero. */
    public Pagina<Movimiento> paginaKardex(Integer insumoId, String tipo, int pagina, int tamano) {
        Sort orden = Sort.by(Sort.Direction.DESC, "creadoEn", "id");
        return Pagina.de(movimientoRepo.buscar(insumoId, tipo == null || tipo.isBlank() ? null : tipo,
                Pagina.pedir(pagina, tamano, orden)));
    }

    public List<Movimiento> kardex(Integer insumoId, int limite) {
        PageRequest pagina = PageRequest.of(0, limite);
        return insumoId == null ? movimientoRepo.ultimos(pagina) : movimientoRepo.ultimosDeInsumo(insumoId, pagina);
    }

    /**
     * Movimiento manual: ENTRADA suma, MERMA resta (dañado o vencido),
     * AJUSTE fija el stock al conteo físico y registra la diferencia.
     *
     * @return el stock resultante
     */
    @Transactional
    public BigDecimal registrarMovimiento(Integer insumoId, String tipo, BigDecimal cantidad, String motivo,
            String usuario) {
        Insumo insumo = buscar(insumoId);
        BigDecimal resultante;
        BigDecimal registrada = cantidad;
        switch (tipo) {
            case "ENTRADA" -> {
                exigirPositivo(cantidad);
                insumoRepo.sumarStock(insumoId, cantidad);
                resultante = insumoRepo.stockActual(insumoId);
            }
            case "MERMA" -> {
                exigirPositivo(cantidad);
                if (insumoRepo.sumarStock(insumoId, cantidad.negate()) == 0) {
                    throw new ValidacionException("La merma es mayor que el stock disponible");
                }
                resultante = insumoRepo.stockActual(insumoId);
            }
            case "AJUSTE" -> {
                // Diferencia entre lo contado y lo que decía el sistema (puede ser negativa).
                registrada = cantidad.subtract(insumoRepo.stockActual(insumoId));
                insumoRepo.sumarStock(insumoId, registrada);
                resultante = insumoRepo.stockActual(insumoId);
            }
            default -> throw new ValidacionException("Tipo de movimiento inválido");
        }
        movimientoRepo.save(new Movimiento(insumo, tipo, registrada, resultante,
                CategoriaService.vacioANull(motivo), null, usuario));
        movimientoRepo.flush();
        alertas.evaluarStock(insumoId);
        return resultante;
    }

    private static void exigirPositivo(BigDecimal cantidad) {
        if (cantidad.signum() <= 0) {
            throw new ValidacionException("La cantidad debe ser mayor que cero");
        }
    }

    // ---------- Venta del POS con descuento por receta (HU-03) ----------

    /**
     * Registra el pedido con sus platos y descuenta automáticamente los insumos de cada receta.
     * Si algún insumo no alcanza, no se guarda nada (ni el pedido ni los descuentos).
     *
     * @return un resumen de lo descontado
     */
    @Transactional
    public String registrarPedido(Pedido p, List<DetallePedidoRequest> items, String usuario) {
        List<Plato> platos = new ArrayList<>();
        p.getDetalles().clear();
        for (DetallePedidoRequest it : items) {
            Plato plato = platoRepo.findById(it.platoId())
                    .orElseThrow(() -> new ValidacionException("El plato seleccionado no existe"));
            PedidoDetalle d = new PedidoDetalle();
            d.setPedido(p);
            d.setPlatoId(plato.getId());
            d.setProducto(plato.getNombre());
            d.setCantidad(it.cantidad());
            d.setPrecioUnitario(plato.getPrecio());
            p.getDetalles().add(d);
            platos.add(plato);
        }
        // Resumen en la cabecera para el inicio y los reportes.
        String nombres = String.join(", ", p.getDetalles().stream().map(PedidoDetalle::getProducto).toList());
        p.setProducto(nombres.length() > 100 ? nombres.substring(0, 99) + "…" : nombres);
        p.setCantidad(p.getDetalles().stream().mapToInt(PedidoDetalle::getCantidad).sum());
        p.setPlatoId(platos.get(0).getId());
        // Se marca como procesado en la misma transacción: no se puede descontar dos veces.
        p.setStockDescontado(platos.stream().anyMatch(pl -> !pl.getReceta().isEmpty()));
        pedidoRepo.saveAndFlush(p);

        if (!p.isStockDescontado()) {
            return "Los platos no tienen receta: no se descontaron insumos.";
        }
        Map<Insumo, BigDecimal> total = new LinkedHashMap<>();
        for (int i = 0; i < platos.size(); i++) {
            Plato plato = platos.get(i);
            int cantidad = p.getDetalles().get(i).getCantidad();
            for (RecetaItem item : plato.getReceta()) {
                Insumo insumo = item.getInsumo();
                BigDecimal necesario = item.getCantidad().multiply(BigDecimal.valueOf(cantidad));
                if (insumoRepo.sumarStock(insumo.getId(), necesario.negate()) == 0) {
                    throw new ValidacionException("Stock insuficiente de " + insumo.getNombre() + " para "
                            + plato.getNombre() + ": se necesitan " + Numeros.texto(necesario) + " "
                            + insumo.getUnidad() + ". Registra una entrada en Insumos.");
                }
                movimientoRepo.save(new Movimiento(insumo, "SALIDA", necesario, insumoRepo.stockActual(insumo.getId()),
                        "Venta POS: " + cantidad + " × " + plato.getNombre(), "PED-" + p.getId(), usuario));
                total.merge(insumo, necesario, BigDecimal::add);
            }
        }
        movimientoRepo.flush();
        total.keySet().forEach(insumo -> alertas.evaluarStock(insumo.getId()));
        StringBuilder resumen = new StringBuilder("Insumos descontados: ");
        total.forEach((insumo, cantidad) -> resumen.append(insumo.getNombre()).append(' ')
                .append(Numeros.texto(cantidad)).append(' ').append(insumo.getUnidad()).append(", "));
        return resumen.substring(0, resumen.length() - 2) + ".";
    }

    /**
     * Cambia los platos de un pedido no entregado: devuelve al stock lo que descontó la venta anterior
     * (queda en el kardex como salida negativa, así la IA no lo cuenta como consumo) y descuenta lo nuevo.
     */
    @Transactional
    public String actualizarPedido(Integer id, PedidoRequest r, String estado, String usuario) {
        Pedido p = pedidoModificable(id, "editar");
        p.setCliente(r.cliente().trim());
        p.setMesero(r.mesero().trim());
        p.setMesa(r.mesa());
        p.setEstado(estado);
        devolverInsumos(p, "Edición de pedido: se devuelve lo descontado antes", usuario);
        return registrarPedido(p, r.detalles(), usuario);
    }

    /**
     * Anula un pedido no entregado en lugar de borrarlo: devuelve sus insumos al stock (con registro en
     * el kardex) y guarda cuándo y quién lo anuló.
     */
    @Transactional
    public String anularPedido(Integer id, String usuario) {
        Pedido p = pedidoModificable(id, "anular");
        String devuelto = devolverInsumos(p, "Pedido anulado: se devuelven sus insumos", usuario);
        p.setEstado(Pedido.ANULADO);
        p.setAnuladoEn(OffsetDateTime.now());
        p.setAnuladoPor(usuario);
        pedidoRepo.save(p);
        return devuelto.isEmpty() ? "No había insumos que devolver." : "Se devolvieron al stock: " + devuelto + ".";
    }

    private Pedido pedidoModificable(Integer id, String accion) {
        Pedido p = pedidoRepo.findById(id).orElseThrow(() -> new NoEncontradoException("Pedido no encontrado"));
        if (Pedido.ANULADO.equals(p.getEstado())) {
            throw new ValidacionException("El pedido está anulado: no se puede " + accion);
        }
        if ("Entregado".equals(p.getEstado())) {
            throw new ValidacionException("El pedido ya fue entregado: no se puede " + accion);
        }
        return p;
    }

    /**
     * Devuelve al stock lo que descontó el pedido. Queda en el kardex como salida negativa con la misma
     * referencia, así la IA no lo cuenta como consumo.
     *
     * @return lo devuelto, p. ej. "Papas 0.4 kg, Arroz 0.15 kg"
     */
    private String devolverInsumos(Pedido p, String motivo, String usuario) {
        String referencia = "PED-" + p.getId();
        StringBuilder devuelto = new StringBuilder();
        for (Object[] fila : movimientoRepo.salidasPorInsumo(referencia)) {
            Insumo insumo = (Insumo) fila[0];
            BigDecimal descontado = (BigDecimal) fila[1];
            if (descontado.signum() > 0) {
                insumoRepo.sumarStock(insumo.getId(), descontado);
                movimientoRepo.save(new Movimiento(insumo, "SALIDA", descontado.negate(),
                        insumoRepo.stockActual(insumo.getId()), motivo, referencia, usuario));
                devuelto.append(devuelto.isEmpty() ? "" : ", ").append(insumo.getNombre()).append(' ')
                        .append(Numeros.texto(descontado)).append(' ').append(insumo.getUnidad());
            }
        }
        movimientoRepo.flush();
        return devuelto.toString();
    }
}
