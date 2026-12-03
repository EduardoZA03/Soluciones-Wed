package com.calsoft.config;

import com.calsoft.servicio.AlertaService;
import com.calsoft.servicio.Calendario;
import com.calsoft.servicio.ModeloIaService;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Al arrancar el backend:
 *  1. Aplica el esquema (schema.sql, idempotente; también migra bases anteriores).
 *  2. Crea el usuario admin (clave 1234) y garantiza que exista un Administrador.
 *  3. Siembra datos de demostración solo en las tablas vacías: categorías,
 *     proveedores, insumos, carta con recetas, reservas y pedidos.
 *  4. Mantiene 3 años de consumo histórico simulado, hasta ayer, para que la IA tenga de qué aprender.
 *  5. Entrena el modelo de machine learning si todavía no hay uno activo.
 */
@Component
public class EsquemaYDatosIniciales implements ApplicationRunner {

    private static final Logger LOG = Logger.getLogger(EsquemaYDatosIniciales.class.getName());

    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final AlertaService alertas;
    private final ModeloIaService modeloIa;
    /** Si el histórico demo se mantiene al día (desactivar cuando el restaurante use datos reales). */
    private final boolean historialDemo;

    public EsquemaYDatosIniciales(JdbcTemplate jdbc, PasswordEncoder encoder, AlertaService alertas,
            ModeloIaService modeloIa, @Value("${calsoft.demo.historial:true}") boolean historialDemo) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.alertas = alertas;
        this.modeloIa = modeloIa;
        this.historialDemo = historialDemo;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        try (InputStream in = new ClassPathResource("schema.sql").getInputStream()) {
            // El driver de PostgreSQL acepta todo el script (con bloques DO $$) en una sola ejecución.
            jdbc.execute(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        sembrarAdmin();
        sembrarCategorias();
        sembrarProveedores();
        sembrarInsumos();
        sembrarCarta();
        sembrarReservas();
        sembrarPedidos();
        if (historialDemo || vacia("movimientos")) {
            prepararHistorial();
        }
        alertas.evaluarTodo();
        modeloIa.asegurarModelo();
        LOG.info("CalSoft: base de datos lista");
    }

    private boolean vacia(String tabla) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + tabla, Integer.class);
        return n == null || n == 0;
    }

    private void sembrarAdmin() {
        int creado = jdbc.update("INSERT INTO usuarios (usuario, clave, rol) VALUES ('admin', ?, 'Administrador') "
                + "ON CONFLICT (usuario) DO NOTHING", encoder.encode("1234"));
        if (creado > 0) {
            LOG.info("CalSoft: usuario 'admin' creado (clave de desarrollo: 1234)");
        }
        // Siempre debe existir un Administrador (p. ej. en bases de versiones anteriores).
        jdbc.update("UPDATE usuarios SET rol = 'Administrador' WHERE usuario = 'admin' "
                + "AND NOT EXISTS (SELECT 1 FROM usuarios WHERE rol = 'Administrador')");
    }

    private void sembrarCategorias() {
        if (!vacia("categorias")) {
            return;
        }
        String[][] categorias = {
            {"Carnes", "Pollo, res, cerdo y menudencias"},
            {"Verduras", "Tubérculos, ajíes y hortalizas"},
            {"Abarrotes", "Arroz, aceite, condimentos y secos"},
            {"Bebidas", "Gaseosas, cervezas y jugos"},
        };
        for (String[] c : categorias) {
            jdbc.update("INSERT INTO categorias (nombre, descripcion) VALUES (?, ?)", c[0], c[1]);
        }
    }

    private void sembrarProveedores() {
        if (!vacia("proveedores")) {
            return;
        }
        // api_url NULL = usa el proveedor simulado incluido en el backend.
        jdbc.update("INSERT INTO proveedores (nombre, ruc, telefono, email, api_key) VALUES (?, ?, ?, ?, ?)",
                "Distribuidora Arequipa SAC", "20512345671", "987111222", "ventas@distarequipa.pe", "demo-arequipa-2026");
        jdbc.update("INSERT INTO proveedores (nombre, ruc, telefono, email, api_key) VALUES (?, ?, ?, ?, ?)",
                "Bebidas del Norte EIRL", "20698765432", "986333444", "pedidos@bebidasnorte.pe", "demo-bebidas-2026");
        // Proveedor habitual de los insumos que ya existían (bases anteriores).
        jdbc.update("UPDATE inventario i SET proveedor_id = (SELECT id FROM proveedores ORDER BY id DESC LIMIT 1) "
                + "FROM categorias c WHERE i.categoria_id = c.id AND c.nombre = 'Bebidas' AND i.proveedor_id IS NULL");
        jdbc.update("UPDATE inventario SET proveedor_id = (SELECT id FROM proveedores ORDER BY id LIMIT 1) "
                + "WHERE proveedor_id IS NULL");
    }

    private void sembrarInsumos() {
        if (!vacia("inventario")) {
            return;
        }
        Object[][] items = {
            // nombre, categoría, stock, unidad, mínimo, precio, días para vencer (null = no vence)
            {"Pollo entero", "Carnes", 40, "unidad", 10, "18.00", 2},
            {"Papas", "Verduras", 120, "kg", 30, "2.50", 20},
            {"Rocoto", "Verduras", 25, "kg", 10, "6.00", 20},
            {"Arroz", "Abarrotes", 80, "kg", 20, "3.20", null},
            {"Inca Kola 1.5L", "Bebidas", 8, "unidad", 12, "7.50", null}, // bajo stock a propósito
            {"Cerveza", "Bebidas", 60, "unidad", 24, "6.00", null},
        };
        for (Object[] i : items) {
            String proveedor = "Bebidas".equals(i[1]) ? "Bebidas del Norte EIRL" : "Distribuidora Arequipa SAC";
            jdbc.update("INSERT INTO inventario (producto, categoria_id, stock, unidad, stock_minimo, precio, "
                    + "fecha_vencimiento, proveedor_id) VALUES (?, (SELECT id FROM categorias WHERE nombre = ?), "
                    + "?, ?, ?, ?, ?, (SELECT id FROM proveedores WHERE nombre = ?))",
                    i[0], i[1], i[2], i[3], i[4], new BigDecimal((String) i[5]),
                    i[6] == null ? null : java.sql.Date.valueOf(LocalDate.now().plusDays((Integer) i[6])), proveedor);
        }
        LOG.info("CalSoft: insumos demo sembrados (6)");
    }

    /** Carta con recetas: cuánto de cada insumo usa una porción. */
    private void sembrarCarta() {
        if (!vacia("platos")) {
            return;
        }
        Object[][] platos = {
            {"Pollo a la brasa", "22.00", new String[][] {{"Pollo entero", "0.25"}, {"Papas", "0.30"}}},
            {"Rocoto relleno", "28.00", new String[][] {{"Rocoto", "0.20"}, {"Papas", "0.25"}}},
            {"Anticuchos", "18.00", new String[][] {{"Papas", "0.20"}}},
            {"Arroz con pollo", "20.00", new String[][] {{"Pollo entero", "0.25"}, {"Arroz", "0.15"}}},
            {"Inca Kola 1.5L", "8.50", new String[][] {{"Inca Kola 1.5L", "1"}}},
            {"Cerveza", "9.00", new String[][] {{"Cerveza", "1"}}},
        };
        for (Object[] p : platos) {
            Integer platoId = jdbc.queryForObject("INSERT INTO platos (nombre, precio) VALUES (?, ?) RETURNING id",
                    Integer.class, p[0], new BigDecimal((String) p[1]));
            for (String[] r : (String[][]) p[2]) {
                jdbc.update("INSERT INTO recetas (plato_id, insumo_id, cantidad) "
                        + "SELECT ?, id, ? FROM inventario WHERE producto = ? ORDER BY id LIMIT 1",
                        platoId, new BigDecimal(r[1]), r[0]);
            }
        }
        jdbc.update("UPDATE pedidos p SET plato_id = pl.id FROM platos pl WHERE p.plato_id IS NULL AND pl.nombre = p.producto");
        LOG.info("CalSoft: carta demo sembrada (6 platos con receta)");
    }

    private void sembrarReservas() {
        if (!vacia("reservas")) {
            return;
        }
        LocalDate manana = LocalDate.now().plusDays(1);
        jdbc.update("INSERT INTO reservas (cliente, telefono, fecha, hora, personas, mesa, estado) VALUES "
                + "('Familia Quispe', '987654321', ?, '13:30', 6, 4, 'Confirmada'), "
                + "('Pedro Ramos', '999111222', ?, '20:00', 2, 7, 'Pendiente'), "
                + "('Empresa XYZ', '988777666', ?, '14:00', 12, 1, 'Pendiente')",
                java.sql.Date.valueOf(manana), java.sql.Date.valueOf(manana), java.sql.Date.valueOf(manana.plusDays(1)));
    }

    private void sembrarPedidos() {
        if (!vacia("pedidos")) {
            return;
        }
        jdbc.update("INSERT INTO pedidos (cliente, mesero, producto, cantidad, mesa, estado, plato_id) "
                + "SELECT v.cliente, v.mesero, v.producto, v.cantidad, v.mesa, v.estado, pl.id FROM (VALUES "
                + "('Ana', 'Carlos', 'Pollo a la brasa', 2, 4, 'Pendiente'), "
                + "('Luis', 'Marta', 'Anticuchos', 1, 7, 'En cocina'), "
                + "('Sofía', 'Carlos', 'Rocoto relleno', 3, 2, 'Entregado')) "
                + "AS v(cliente, mesero, producto, cantidad, mesa, estado) "
                + "LEFT JOIN platos pl ON pl.nombre = v.producto");
    }

    /** Días de consumo histórico simulado (3 años: ~6500 registros para entrenar el modelo de IA). */
    static final int DIAS_DEMO = 3 * 365;
    /** Día desde el que se cuenta el crecimiento del negocio en la simulación. */
    private static final LocalDate ORIGEN_DEMO = LocalDate.of(2024, 1, 1);
    private static final Map<String, Double> CONSUMO_BASE = Map.of("Pollo entero", 5.0, "Papas", 8.0,
            "Rocoto", 1.8, "Arroz", 4.0, "Inca Kola 1.5L", 3.0, "Cerveza", 6.0);
    private static final double[] FACTOR_DIA = {0.8, 0.75, 0.85, 0.95, 1.25, 1.5, 1.4}; // lunes..domingo
    private static final Set<String> BEBIDAS = Set.of("Inca Kola 1.5L", "Cerveza");
    private static final Set<String> PLATOS_DE_INVIERNO = Set.of("Rocoto", "Papas"); // rocoto relleno

    /**
     * Histórico de consumo simulado de los últimos 3 años, hasta ayer. Son registros históricos
     * (referencia HIST): no cambian el stock actual. Si la base tiene el histórico corto de versiones
     * anteriores (8 semanas), se reemplaza; si ya está completo, solo se agregan los días que falten.
     * Cada día usa su propia semilla: el resultado es siempre el mismo para la misma fecha.
     */
    private void prepararHistorial() {
        LocalDate ayer = LocalDate.now().minusDays(1);
        LocalDate desde = ayer.minusDays(DIAS_DEMO - 1);
        LocalDate primero = jdbc.queryForObject(
                "SELECT MIN(creado_en)::date FROM movimientos WHERE referencia = 'HIST'", LocalDate.class);
        LocalDate ultimo = jdbc.queryForObject(
                "SELECT MAX(creado_en)::date FROM movimientos WHERE referencia = 'HIST'", LocalDate.class);
        boolean sinReservasDemo = jdbc.queryForObject("SELECT COUNT(*) FROM reservas WHERE demo", Long.class) == 0;
        LocalDate inicio;
        if (primero == null || primero.isAfter(desde) || sinReservasDemo) {
            int borrados = jdbc.update("DELETE FROM movimientos WHERE referencia = 'HIST'");
            if (borrados > 0) {
                LOG.info("CalSoft: se regenera el histórico demo (" + borrados + " movimientos) con 3 años y reservas");
            }
            inicio = desde;
        } else if (ultimo.isBefore(ayer)) {
            inicio = ultimo.plusDays(1);
        } else {
            sembrarReservasDemo(ayer.plusDays(1));
            return;
        }
        sembrarReservasDemo(inicio);
        List<Object[]> filas = new ArrayList<>();
        jdbc.query("SELECT id, producto FROM inventario ORDER BY id", rs -> {
            String producto = rs.getString("producto");
            Double base = CONSUMO_BASE.get(producto);
            if (base == null) {
                return;
            }
            for (LocalDate dia = inicio; !dia.isAfter(ayer); dia = dia.plusDays(1)) {
                SplittableRandom azar = new SplittableRandom(dia.toEpochDay() * 1_000 + rs.getInt("id"));
                filas.add(filaDemo(rs.getInt("id"), consumoDemo(producto, base, dia, azar, personasDemo(dia)), dia));
            }
        });
        insertarDemo(filas);
        LOG.info("CalSoft: historial demo hasta " + ayer + " (" + filas.size() + " movimientos nuevos)");
    }

    private static final double[] RESERVAS_DIA = {4, 3, 5, 7, 14, 22, 18}; // personas típicas, lunes..domingo
    private static final String[] CLIENTES_DEMO = {"Familia Quispe", "Familia Mamani", "Familia Flores", "Familia Huamán",
        "Rosa Condori", "Jorge Torres", "Lucía Vargas", "Miguel Chávez", "Carmen Rojas", "Empresa Andina SAC",
        "Colegio San José", "Ana Gutiérrez", "Luis Paredes", "Familia Zúñiga", "Patricia Linares"};

    /** Personas con reserva que se esperan un día normal (crecen con el negocio y en feriados). */
    static double reservasEsperadas(LocalDate dia) {
        double anios = ChronoUnit.DAYS.between(ORIGEN_DEMO, dia) / 365.0;
        return RESERVAS_DIA[dia.getDayOfWeek().getValue() - 1] * (1 + 0.08 * anios) * (Calendario.esFeriado(dia) ? 1.3 : 1);
    }

    /** Una reserva simulada. */
    record ReservaDemo(String cliente, int personas, int mesa, LocalTime hora, boolean cancelada) { }

    /**
     * Reservas simuladas de un día (siempre las mismas para la misma fecha): grupos de 2 a 8
     * personas hasta llegar a entre 50 % y 150 % de lo esperado, a veces un evento de 15 a 30
     * personas, y un 6 % se cancela.
     */
    static List<ReservaDemo> reservasDemo(LocalDate dia) {
        SplittableRandom azar = new SplittableRandom(dia.toEpochDay() * 1_000 + 999);
        double meta = reservasEsperadas(dia) * (0.5 + azar.nextDouble());
        List<ReservaDemo> l = new ArrayList<>();
        int total = 0;
        if (azar.nextDouble() < 0.05) {
            int evento = 15 + azar.nextInt(16);
            l.add(new ReservaDemo(CLIENTES_DEMO[9 + azar.nextInt(2)], evento, 1, LocalTime.of(13, 0), false));
            total += evento;
        }
        while (total < meta) {
            int personas = 2 + azar.nextInt(7);
            boolean cancelada = azar.nextDouble() < 0.06;
            l.add(new ReservaDemo(CLIENTES_DEMO[azar.nextInt(CLIENTES_DEMO.length)], personas, 1 + azar.nextInt(12),
                    LocalTime.of(12 + azar.nextInt(10), azar.nextBoolean() ? 0 : 30), cancelada));
            if (!cancelada) {
                total += personas;
            }
        }
        return l;
    }

    /** Personas con reserva no cancelada de un día simulado. */
    static int personasDemo(LocalDate dia) {
        return reservasDemo(dia).stream().filter(r -> !r.cancelada()).mapToInt(ReservaDemo::personas).sum();
    }

    /** Guarda las reservas demo desde `desde` hasta dentro de una semana, sin repetir días ya cargados. */
    private void sembrarReservasDemo(LocalDate desde) {
        LocalDate hoy = LocalDate.now();
        LocalDate hasta = hoy.plusDays(6);
        Set<LocalDate> cargados = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT DISTINCT fecha FROM reservas WHERE demo AND fecha >= ?", LocalDate.class, desde));
        List<Object[]> filas = new ArrayList<>();
        for (LocalDate dia = desde; !dia.isAfter(hasta); dia = dia.plusDays(1)) {
            if (cargados.contains(dia)) {
                continue;
            }
            for (ReservaDemo r : reservasDemo(dia)) {
                String estado = r.cancelada() ? "Cancelada" : dia.isBefore(hoy) ? "Confirmada" : "Pendiente";
                filas.add(new Object[] {r.cliente(), java.sql.Date.valueOf(dia), java.sql.Time.valueOf(r.hora()),
                    r.personas(), r.mesa(), estado});
            }
        }
        jdbc.batchUpdate("INSERT INTO reservas (cliente, fecha, hora, personas, mesa, estado, demo) "
                + "VALUES (?, ?, ?, ?, ?, ?, TRUE)", filas);
        if (!filas.isEmpty()) {
            LOG.info("CalSoft: " + filas.size() + " reservas demo cargadas");
        }
    }

    /**
     * Consumo simulado de un día: base × día de la semana × crecimiento del negocio (8 % al año) ×
     * quincena o fin de mes (+20 %) × feriado (+35 %) × temporada × reservas × ruido de ±12 %.
     * Temporada: las bebidas se venden más en verano y menos en invierno; el rocoto relleno, al revés.
     * Reservas: cada persona por encima (o por debajo) de lo esperado ese día suma (o resta) 1.5 %.
     */
    static double consumoDemo(String producto, double base, LocalDate dia, RandomGenerator azar, int personas) {
        int mes = dia.getMonthValue();
        double temporada = 1;
        if (BEBIDAS.contains(producto)) {
            temporada = mes == 12 || mes <= 3 ? 1.25 : mes >= 6 && mes <= 8 ? 0.85 : 1;
        } else if (PLATOS_DE_INVIERNO.contains(producto) && mes >= 6 && mes <= 8) {
            temporada = 1.15;
        }
        double anios = ChronoUnit.DAYS.between(ORIGEN_DEMO, dia) / 365.0;
        return base * FACTOR_DIA[dia.getDayOfWeek().getValue() - 1] * (1 + 0.08 * anios)
                * (Calendario.esDiaDePago(dia) ? 1.2 : 1) * (Calendario.esFeriado(dia) ? 1.35 : 1)
                * temporada * efectoReservas(dia, personas) * (0.88 + azar.nextDouble() * 0.24);
    }

    static double efectoReservas(LocalDate dia, int personas) {
        return Math.max(0.75, Math.min(1.6, 1 + 0.015 * (personas - reservasEsperadas(dia))));
    }

    private static Object[] filaDemo(int insumoId, double valor, LocalDate dia) {
        return new Object[] {insumoId, BigDecimal.valueOf(valor).setScale(2, RoundingMode.HALF_UP),
            Timestamp.valueOf(dia.atTime(13, 0))};
    }

    private void insertarDemo(List<Object[]> filas) {
        jdbc.batchUpdate("INSERT INTO movimientos (insumo_id, tipo, cantidad, motivo, referencia, usuario, creado_en) "
                + "VALUES (?, 'SALIDA', ?, 'Consumo histórico (datos demo)', 'HIST', 'sistema', ?)", filas);
    }
}
