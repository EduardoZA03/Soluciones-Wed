-- =====================================================
--  CalSoft - La Crianza Arequipeña
--  Esquema de base de datos (PostgreSQL)
-- =====================================================
--  Es idempotente: se puede ejecutar varias veces sin error.
--  El backend lo ejecuta solo al arrancar (EsquemaYDatosIniciales)
--  y también actualiza bases de versiones anteriores sin perder datos.
-- =====================================================

-- ---------- Seguridad ----------
CREATE TABLE IF NOT EXISTS usuarios (
    id        SERIAL PRIMARY KEY,
    usuario   VARCHAR(50)  NOT NULL UNIQUE,
    clave     VARCHAR(255) NOT NULL,            -- siempre hash BCrypt, nunca texto plano
    rol       VARCHAR(30)  NOT NULL DEFAULT 'Empleado',
    creado_en TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- ---------- Tablas maestras ----------
CREATE TABLE IF NOT EXISTS categorias (
    id          SERIAL PRIMARY KEY,
    nombre      VARCHAR(50)  NOT NULL UNIQUE,
    descripcion VARCHAR(200),
    creado_en   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Si api_url está vacío se usa el proveedor simulado del propio backend.
CREATE TABLE IF NOT EXISTS proveedores (
    id        SERIAL PRIMARY KEY,
    nombre    VARCHAR(100) NOT NULL,
    ruc       VARCHAR(11),
    telefono  VARCHAR(30),
    email     VARCHAR(100),
    api_url   VARCHAR(255),
    api_key   VARCHAR(100),
    creado_en TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Insumos (tabla "inventario")
CREATE TABLE IF NOT EXISTS inventario (
    id                SERIAL PRIMARY KEY,
    producto          VARCHAR(100)  NOT NULL,
    categoria_id      INTEGER       REFERENCES categorias (id),
    stock             NUMERIC(12,3) NOT NULL DEFAULT 0 CHECK (stock >= 0),
    unidad            VARCHAR(20)   NOT NULL DEFAULT 'unidad',
    stock_minimo      NUMERIC(12,3) NOT NULL DEFAULT 0 CHECK (stock_minimo >= 0),
    precio            NUMERIC(10,2) NOT NULL DEFAULT 0 CHECK (precio >= 0),
    fecha_vencimiento DATE,
    proveedor_id      INTEGER       REFERENCES proveedores (id) ON DELETE SET NULL,
    creado_en         TIMESTAMPTZ   NOT NULL DEFAULT now()
);

-- Migración de bases anteriores: stock entero → decimal, columnas nuevas
DO $$
BEGIN
    IF (SELECT data_type FROM information_schema.columns
        WHERE table_name = 'inventario' AND column_name = 'stock') = 'integer' THEN
        ALTER TABLE inventario ALTER COLUMN stock TYPE NUMERIC(12,3);
        ALTER TABLE inventario ALTER COLUMN stock_minimo TYPE NUMERIC(12,3);
    END IF;
END $$;

ALTER TABLE inventario ADD COLUMN IF NOT EXISTS categoria_id INTEGER REFERENCES categorias (id);
ALTER TABLE inventario ADD COLUMN IF NOT EXISTS fecha_vencimiento DATE;
ALTER TABLE inventario ADD COLUMN IF NOT EXISTS proveedor_id INTEGER
    REFERENCES proveedores (id) ON DELETE SET NULL;

-- Migración: la categoría era un texto dentro del insumo; ahora es una tabla maestra.
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'inventario' AND column_name = 'categoria') THEN
        INSERT INTO categorias (nombre)
            SELECT DISTINCT categoria FROM inventario WHERE categoria IS NOT NULL
            ON CONFLICT (nombre) DO NOTHING;
        UPDATE inventario i SET categoria_id = c.id
            FROM categorias c WHERE c.nombre = i.categoria AND i.categoria_id IS NULL;
        ALTER TABLE inventario DROP COLUMN categoria;
    END IF;
END $$;

-- Carta del restaurante y recetas (insumos por porción)
CREATE TABLE IF NOT EXISTS platos (
    id        SERIAL PRIMARY KEY,
    nombre    VARCHAR(100)  NOT NULL UNIQUE,
    precio    NUMERIC(10,2) NOT NULL DEFAULT 0 CHECK (precio >= 0),
    activo    BOOLEAN       NOT NULL DEFAULT true,
    creado_en TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS recetas (
    id        SERIAL PRIMARY KEY,
    plato_id  INTEGER       NOT NULL REFERENCES platos (id) ON DELETE CASCADE,
    insumo_id INTEGER       NOT NULL REFERENCES inventario (id) ON DELETE CASCADE,
    cantidad  NUMERIC(12,3) NOT NULL CHECK (cantidad > 0),
    UNIQUE (plato_id, insumo_id)
);

-- ---------- Operación ----------
CREATE TABLE IF NOT EXISTS pedidos (
    id               SERIAL PRIMARY KEY,
    cliente          VARCHAR(100) NOT NULL,
    mesero           VARCHAR(100) NOT NULL,
    producto         VARCHAR(100) NOT NULL,
    cantidad         INTEGER      NOT NULL CHECK (cantidad > 0),
    mesa             INTEGER      NOT NULL CHECK (mesa > 0),
    estado           VARCHAR(20)  NOT NULL DEFAULT 'Pendiente'
                     CHECK (estado IN ('Pendiente', 'En cocina', 'Entregado', 'Anulado')),
    plato_id         INTEGER      REFERENCES platos (id) ON DELETE SET NULL,
    stock_descontado BOOLEAN      NOT NULL DEFAULT false,   -- evita descontar dos veces
    creado_en        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS plato_id INTEGER REFERENCES platos (id) ON DELETE SET NULL;
ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS stock_descontado BOOLEAN NOT NULL DEFAULT false;
CREATE INDEX IF NOT EXISTS idx_pedidos_estado ON pedidos (estado);

-- Platos de cada pedido (carrito del POS)
CREATE TABLE IF NOT EXISTS pedido_detalles (
    id              SERIAL PRIMARY KEY,
    pedido_id       INTEGER       NOT NULL REFERENCES pedidos (id) ON DELETE CASCADE,
    plato_id        INTEGER       REFERENCES platos (id) ON DELETE SET NULL,
    producto        VARCHAR(100)  NOT NULL,
    cantidad        INTEGER       NOT NULL CHECK (cantidad > 0),
    precio_unitario NUMERIC(10,2)
);

CREATE INDEX IF NOT EXISTS idx_pedido_detalles_pedido ON pedido_detalles (pedido_id);

-- Pedidos de un solo plato registrados antes del carrito
INSERT INTO pedido_detalles (pedido_id, plato_id, producto, cantidad)
SELECT p.id, p.plato_id, p.producto, p.cantidad FROM pedidos p
WHERE NOT EXISTS (SELECT 1 FROM pedido_detalles d WHERE d.pedido_id = p.id);

CREATE TABLE IF NOT EXISTS reservas (
    id        SERIAL PRIMARY KEY,
    cliente   VARCHAR(100) NOT NULL,
    telefono  VARCHAR(30),
    fecha     DATE         NOT NULL,
    hora      TIME         NOT NULL,
    personas  INTEGER      NOT NULL CHECK (personas > 0),
    mesa      INTEGER      NOT NULL CHECK (mesa > 0),
    estado    VARCHAR(20)  NOT NULL DEFAULT 'Pendiente'
              CHECK (estado IN ('Pendiente', 'Confirmada', 'Cancelada')),
    creado_en TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_reservas_fecha ON reservas (fecha);

-- ---------- Inventario con IA e interoperabilidad ----------
-- Kardex: cada cambio de stock queda registrado (también es el histórico de la IA)
CREATE TABLE IF NOT EXISTS movimientos (
    id               SERIAL PRIMARY KEY,
    insumo_id        INTEGER       NOT NULL REFERENCES inventario (id) ON DELETE CASCADE,
    tipo             VARCHAR(10)   NOT NULL CHECK (tipo IN ('ENTRADA', 'SALIDA', 'MERMA', 'AJUSTE')),
    cantidad         NUMERIC(12,3) NOT NULL,
    stock_resultante NUMERIC(12,3),
    motivo           VARCHAR(200),
    referencia       VARCHAR(50),
    usuario          VARCHAR(50),
    creado_en        TIMESTAMPTZ   NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_movimientos_insumo ON movimientos (insumo_id, creado_en);

-- Alertas automáticas de stock mínimo y vencimiento
CREATE TABLE IF NOT EXISTS alertas (
    id           SERIAL PRIMARY KEY,
    insumo_id    INTEGER      NOT NULL REFERENCES inventario (id) ON DELETE CASCADE,
    tipo         VARCHAR(20)  NOT NULL CHECK (tipo IN ('STOCK_MINIMO', 'VENCIMIENTO')),
    mensaje      VARCHAR(255) NOT NULL,
    estado       VARCHAR(12)  NOT NULL DEFAULT 'Pendiente' CHECK (estado IN ('Pendiente', 'Atendida')),
    creado_en    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    atendida_en  TIMESTAMPTZ,
    atendida_por VARCHAR(50)
);

-- Solo una alerta pendiente por insumo y tipo
CREATE UNIQUE INDEX IF NOT EXISTS ux_alertas_pendiente
    ON alertas (insumo_id, tipo) WHERE estado = 'Pendiente';

-- Órdenes de compra a proveedores
CREATE TABLE IF NOT EXISTS ordenes_compra (
    id                     SERIAL PRIMARY KEY,
    codigo                 VARCHAR(40) NOT NULL UNIQUE,   -- va en el QR
    proveedor_id           INTEGER     NOT NULL REFERENCES proveedores (id),
    estado                 VARCHAR(30) NOT NULL DEFAULT 'Borrador'
                           CHECK (estado IN ('Borrador', 'Aprobada', 'Enviada', 'Confirmada', 'Rechazada',
                                             'Recibida', 'Recibida con incidencia', 'Cancelada')),
    alerta_id              INTEGER     REFERENCES alertas (id) ON DELETE SET NULL,
    fecha_entrega          DATE,
    confirmacion_proveedor VARCHAR(60),
    creado_por             VARCHAR(50),
    creado_en              TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS orden_items (
    id                SERIAL PRIMARY KEY,
    orden_id          INTEGER       NOT NULL REFERENCES ordenes_compra (id) ON DELETE CASCADE,
    insumo_id         INTEGER       NOT NULL REFERENCES inventario (id),
    cantidad          NUMERIC(12,3) NOT NULL CHECK (cantidad > 0),
    precio_unitario   NUMERIC(10,2) NOT NULL DEFAULT 0 CHECK (precio_unitario >= 0),
    disponible        BOOLEAN,
    cantidad_recibida NUMERIC(12,3),
    UNIQUE (orden_id, insumo_id)
);

-- Línea de tiempo de cada orden (trazabilidad)
CREATE TABLE IF NOT EXISTS orden_eventos (
    id        SERIAL PRIMARY KEY,
    orden_id  INTEGER     NOT NULL REFERENCES ordenes_compra (id) ON DELETE CASCADE,
    estado    VARCHAR(30) NOT NULL,
    detalle   TEXT,
    usuario   VARCHAR(50),
    creado_en TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------- Trazabilidad ----------
-- Pedidos: quién lo registró y, si se anuló, cuándo y quién (ya no se borran).
ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS creado_por  VARCHAR(50);
ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS anulado_en  TIMESTAMPTZ;
ALTER TABLE pedidos ADD COLUMN IF NOT EXISTS anulado_por VARCHAR(50);
ALTER TABLE pedidos DROP CONSTRAINT IF EXISTS pedidos_estado_check;
ALTER TABLE pedidos ADD CONSTRAINT pedidos_estado_check
    CHECK (estado IN ('Pendiente', 'En cocina', 'Entregado', 'Anulado'));

-- El usuario como llave foránea. El nombre se guarda además como texto histórico:
-- si el usuario se elimina, la llave queda en NULL pero el nombre sigue en el registro.
ALTER TABLE movimientos    ADD COLUMN IF NOT EXISTS usuario_id      INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;
ALTER TABLE orden_eventos  ADD COLUMN IF NOT EXISTS usuario_id      INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;
ALTER TABLE ordenes_compra ADD COLUMN IF NOT EXISTS creado_por_id   INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;
ALTER TABLE alertas        ADD COLUMN IF NOT EXISTS atendida_por_id INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;
ALTER TABLE pedidos        ADD COLUMN IF NOT EXISTS creado_por_id   INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;
ALTER TABLE pedidos        ADD COLUMN IF NOT EXISTS anulado_por_id  INTEGER REFERENCES usuarios (id) ON DELETE SET NULL;

-- Llena la llave a partir del nombre (argumentos: columna del nombre, columna de la llave).
CREATE OR REPLACE FUNCTION fijar_usuario_id() RETURNS trigger AS $$
BEGIN
    NEW := jsonb_populate_record(NEW, jsonb_build_object(TG_ARGV[1],
        (SELECT id FROM usuarios WHERE usuario = to_jsonb(NEW) ->> TG_ARGV[0])));
    RETURN NEW;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_movimientos_usuario ON movimientos;
CREATE TRIGGER trg_movimientos_usuario BEFORE INSERT OR UPDATE OF usuario ON movimientos
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('usuario', 'usuario_id');
DROP TRIGGER IF EXISTS trg_orden_eventos_usuario ON orden_eventos;
CREATE TRIGGER trg_orden_eventos_usuario BEFORE INSERT OR UPDATE OF usuario ON orden_eventos
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('usuario', 'usuario_id');
DROP TRIGGER IF EXISTS trg_ordenes_creado_por ON ordenes_compra;
CREATE TRIGGER trg_ordenes_creado_por BEFORE INSERT OR UPDATE OF creado_por ON ordenes_compra
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('creado_por', 'creado_por_id');
DROP TRIGGER IF EXISTS trg_alertas_atendida_por ON alertas;
CREATE TRIGGER trg_alertas_atendida_por BEFORE INSERT OR UPDATE OF atendida_por ON alertas
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('atendida_por', 'atendida_por_id');
DROP TRIGGER IF EXISTS trg_pedidos_creado_por ON pedidos;
CREATE TRIGGER trg_pedidos_creado_por BEFORE INSERT OR UPDATE OF creado_por ON pedidos
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('creado_por', 'creado_por_id');
DROP TRIGGER IF EXISTS trg_pedidos_anulado_por ON pedidos;
CREATE TRIGGER trg_pedidos_anulado_por BEFORE INSERT OR UPDATE OF anulado_por ON pedidos
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('anulado_por', 'anulado_por_id');

-- ---------- Auditoría de las tablas maestras ----------
-- Todo alta, cambio o baja en inventario, proveedores y categorías queda registrado con
-- los valores de antes y de después, venga de la aplicación o de pgAdmin.
CREATE TABLE IF NOT EXISTS auditoria (
    id          SERIAL PRIMARY KEY,
    tabla       VARCHAR(30) NOT NULL,
    registro_id INTEGER,
    accion      VARCHAR(10) NOT NULL CHECK (accion IN ('Crear', 'Modificar', 'Eliminar')),
    antes       JSONB,
    despues     JSONB,
    usuario     VARCHAR(50) NOT NULL,
    usuario_id  INTEGER REFERENCES usuarios (id) ON DELETE SET NULL,
    creado_en   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_auditoria_tabla ON auditoria (tabla, creado_en);
-- Nombre del registro al momento del cambio (para reconocerlo aunque el nombre no cambie)
ALTER TABLE auditoria ADD COLUMN IF NOT EXISTS registro VARCHAR(100);
UPDATE auditoria SET registro = LEFT(COALESCE(despues ->> 'producto', despues ->> 'nombre',
                                              antes ->> 'producto', antes ->> 'nombre'), 100)
    WHERE registro IS NULL;

-- El backend indica el usuario con set_config('calsoft.usuario', ..., true) dentro de la
-- transacción; si el cambio se hace directo en la base, se registra el rol de PostgreSQL.
CREATE OR REPLACE FUNCTION auditar_cambios() RETURNS trigger AS $$
DECLARE
    v_viejo   JSONB := CASE WHEN TG_OP <> 'INSERT' THEN to_jsonb(OLD) END;
    v_nuevo   JSONB := CASE WHEN TG_OP <> 'DELETE' THEN to_jsonb(NEW) END;
    v_antes   JSONB;
    v_despues JSONB;
    -- La API key nunca se guarda; el stock ya tiene su propio registro en el kardex.
    v_ignorar TEXT[] := ARRAY['api_key', 'creado_en', 'stock'];
BEGIN
    IF TG_OP = 'UPDATE' THEN
        -- Solo los campos que cambiaron
        SELECT jsonb_object_agg(a.key, a.value), jsonb_object_agg(a.key, d.value)
          INTO v_antes, v_despues
          FROM jsonb_each(v_viejo) a JOIN jsonb_each(v_nuevo) d USING (key)
         WHERE a.value IS DISTINCT FROM d.value AND a.key <> ALL (v_ignorar);
        IF v_viejo ->> 'api_key' IS DISTINCT FROM v_nuevo ->> 'api_key' THEN
            v_antes   := COALESCE(v_antes, '{}') || '{"api_key": "(oculta)"}';
            v_despues := COALESCE(v_despues, '{}') || '{"api_key": "(cambiada)"}';
        END IF;
        IF v_despues IS NULL THEN
            RETURN NULL;   -- solo cambió el stock: ya está en el kardex
        END IF;
    ELSE
        v_antes   := v_viejo - 'api_key';
        v_despues := v_nuevo - 'api_key';
    END IF;

    INSERT INTO auditoria (tabla, registro_id, registro, accion, antes, despues, usuario)
    VALUES (TG_TABLE_NAME, (COALESCE(v_nuevo, v_viejo) ->> 'id')::INTEGER,
            LEFT(COALESCE(COALESCE(v_nuevo, v_viejo) ->> 'producto', COALESCE(v_nuevo, v_viejo) ->> 'nombre'), 100),
            CASE TG_OP WHEN 'INSERT' THEN 'Crear' WHEN 'UPDATE' THEN 'Modificar' ELSE 'Eliminar' END,
            v_antes, v_despues,
            COALESCE(NULLIF(current_setting('calsoft.usuario', true), ''), 'BD: ' || current_user));
    RETURN NULL;
END
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_auditoria_inventario ON inventario;
CREATE TRIGGER trg_auditoria_inventario AFTER INSERT OR UPDATE OR DELETE ON inventario
    FOR EACH ROW EXECUTE FUNCTION auditar_cambios();
DROP TRIGGER IF EXISTS trg_auditoria_proveedores ON proveedores;
CREATE TRIGGER trg_auditoria_proveedores AFTER INSERT OR UPDATE OR DELETE ON proveedores
    FOR EACH ROW EXECUTE FUNCTION auditar_cambios();
DROP TRIGGER IF EXISTS trg_auditoria_categorias ON categorias;
CREATE TRIGGER trg_auditoria_categorias AFTER INSERT OR UPDATE OR DELETE ON categorias
    FOR EACH ROW EXECUTE FUNCTION auditar_cambios();
DROP TRIGGER IF EXISTS trg_auditoria_usuario ON auditoria;
CREATE TRIGGER trg_auditoria_usuario BEFORE INSERT OR UPDATE OF usuario ON auditoria
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('usuario', 'usuario_id');

-- Registros anteriores a la llave
UPDATE movimientos m SET usuario_id = u.id FROM usuarios u
    WHERE m.usuario_id IS NULL AND m.usuario = u.usuario;
UPDATE orden_eventos e SET usuario_id = u.id FROM usuarios u
    WHERE e.usuario_id IS NULL AND e.usuario = u.usuario;
UPDATE ordenes_compra o SET creado_por_id = u.id FROM usuarios u
    WHERE o.creado_por_id IS NULL AND o.creado_por = u.usuario;
UPDATE alertas a SET atendida_por_id = u.id FROM usuarios u
    WHERE a.atendida_por_id IS NULL AND a.atendida_por = u.usuario;

-- ============================================================
-- Modelos de machine learning entrenados (versiones)
-- Cada entrenamiento guarda una versión con sus datos, métricas y el modelo serializado.
-- Solo una versión está activa: la nueva reemplaza a la anterior si se equivoca menos.
-- ============================================================
CREATE TABLE IF NOT EXISTS modelos_ia (
    id                 SERIAL PRIMARY KEY,
    version            INTEGER NOT NULL UNIQUE,
    algoritmo          VARCHAR(80) NOT NULL,
    hiperparametros    TEXT,
    entrenado_en       TIMESTAMPTZ NOT NULL DEFAULT now(),
    origen             VARCHAR(20) NOT NULL CHECK (origen IN ('Inicio', 'Manual', 'Programado')),
    usuario            VARCHAR(50) NOT NULL,
    usuario_id         INTEGER REFERENCES usuarios (id) ON DELETE SET NULL,
    registros          INTEGER NOT NULL,
    insumos            INTEGER NOT NULL,
    datos_desde        DATE,
    datos_hasta        DATE,
    segundos           NUMERIC(8, 2),
    error_modelo       NUMERIC(6, 2),
    error_holt_winters NUMERIC(6, 2),
    error_promedio     NUMERIC(6, 2),
    error_anterior     NUMERIC(6, 2),
    activo             BOOLEAN NOT NULL DEFAULT FALSE,
    decision           TEXT,
    metricas           JSONB,
    importancia        JSONB,
    modelo             BYTEA NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_modelos_ia_activo ON modelos_ia (activo) WHERE activo;
-- Validación por cortes: error de cada combinación de hiperparámetros probada
ALTER TABLE modelos_ia ADD COLUMN IF NOT EXISTS busqueda JSONB;
ALTER TABLE modelos_ia ADD COLUMN IF NOT EXISTS cortes INTEGER;

-- Reservas: las simuladas para entrenar la IA se marcan como demo; el modelo suma personas por fecha
ALTER TABLE reservas ADD COLUMN IF NOT EXISTS demo BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX IF NOT EXISTS ix_reservas_fecha ON reservas (fecha);

DROP TRIGGER IF EXISTS trg_modelos_ia_usuario ON modelos_ia;
CREATE TRIGGER trg_modelos_ia_usuario BEFORE INSERT OR UPDATE OF usuario ON modelos_ia
    FOR EACH ROW EXECUTE FUNCTION fijar_usuario_id('usuario', 'usuario_id');
