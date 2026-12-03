# Modelo de base de datos — CalSoft / La Crianza Arequipeña

Modelo que soporta las historias de usuario HU-01 a HU-09. Reemplaza a la
Figura 3 del documento (que solo tenía `mesas`, `reservas`, `pedidos`,
`usuarios` e `inventario`).

El script completo está en [`backend/src/main/resources/schema.sql`](../backend/src/main/resources/schema.sql).
En el backend, cada tabla es una entidad JPA en `backend/src/main/java/com/calsoft/modelo/`.

**Tablas maestras:** `categorias`, `proveedores`, `inventario` (insumos).

```mermaid
erDiagram
    categorias {
        int id PK
        varchar nombre UK
        varchar descripcion
    }
    usuarios {
        int id PK
        varchar usuario UK
        varchar clave "hash BCrypt"
        varchar rol "Administrador, Almacén, Cocina, Mesero, Empleado"
        timestamptz creado_en
    }
    proveedores {
        int id PK
        varchar nombre
        varchar ruc
        varchar telefono
        varchar email
        varchar api_url "vacío = proveedor simulado"
        varchar api_key
    }
    inventario {
        int id PK
        varchar producto
        int categoria_id FK
        numeric stock
        varchar unidad
        numeric stock_minimo
        numeric precio
        date fecha_vencimiento
        int proveedor_id FK
    }
    platos {
        int id PK
        varchar nombre UK
        numeric precio
        boolean activo
    }
    recetas {
        int id PK
        int plato_id FK
        int insumo_id FK
        numeric cantidad "por porción"
    }
    pedidos {
        int id PK
        varchar cliente
        varchar mesero
        varchar producto
        int cantidad
        int mesa
        varchar estado "Pendiente, En cocina, Entregado, Anulado"
        int plato_id FK
        boolean stock_descontado "evita procesar dos veces"
        varchar creado_por
        int creado_por_id FK
        timestamptz anulado_en
        varchar anulado_por
        int anulado_por_id FK
    }
    pedido_detalles {
        int id PK
        int pedido_id FK
        int plato_id FK
        varchar producto
        int cantidad
        numeric precio_unitario
    }
    movimientos {
        int id PK
        int insumo_id FK
        varchar tipo "ENTRADA, SALIDA, MERMA, AJUSTE"
        numeric cantidad
        numeric stock_resultante
        varchar motivo
        varchar referencia "PED-n, código de OC"
        varchar usuario
        timestamptz creado_en
    }
    alertas {
        int id PK
        int insumo_id FK
        varchar tipo "STOCK_MINIMO, VENCIMIENTO"
        varchar mensaje
        varchar estado "Pendiente, Atendida"
        timestamptz atendida_en
    }
    ordenes_compra {
        int id PK
        varchar codigo UK "va en el QR"
        int proveedor_id FK
        varchar estado
        int alerta_id FK
        date fecha_entrega
        varchar confirmacion_proveedor
    }
    orden_items {
        int id PK
        int orden_id FK
        int insumo_id FK
        numeric cantidad
        numeric precio_unitario
        boolean disponible
        numeric cantidad_recibida
    }
    orden_eventos {
        int id PK
        int orden_id FK
        varchar estado
        text detalle
        varchar usuario
        timestamptz creado_en
    }
    modelos_ia {
        int id PK
        int version UK
        varchar origen "Inicio, Manual, Programado"
        int usuario_id FK
        int registros
        numeric error_modelo "% en la prueba"
        numeric error_holt_winters
        numeric error_promedio
        boolean activo "solo uno"
        text decision
        jsonb metricas
        jsonb importancia
        jsonb busqueda "hiperparámetros probados"
        int cortes
        bytea modelo "modelo serializado"
    }
    reservas {
        int id PK
        varchar cliente
        date fecha
        time hora
        int personas
        int mesa
        varchar estado
        boolean demo "historial simulado"
    }

    categorias ||--o{ inventario : "clasifica"
    proveedores ||--o{ inventario : "abastece"
    proveedores ||--o{ ordenes_compra : "recibe"
    platos ||--o{ recetas : "se prepara con"
    inventario ||--o{ recetas : "se usa en"
    pedidos ||--|{ pedido_detalles : "contiene"
    platos ||--o{ pedido_detalles : "se vende en"
    inventario ||--o{ movimientos : "kardex"
    usuarios |o--o{ movimientos : "registra"
    usuarios |o--o{ orden_eventos : "registra"
    usuarios |o--o{ ordenes_compra : "crea"
    usuarios |o--o{ alertas : "atiende"
    usuarios |o--o{ pedidos : "registra o anula"
    usuarios |o--o{ modelos_ia : "entrena"
    inventario ||--o{ alertas : "genera"
    alertas |o--o{ ordenes_compra : "origina"
    ordenes_compra ||--|{ orden_items : "contiene"
    inventario ||--o{ orden_items : "se pide en"
    ordenes_compra ||--o{ orden_eventos : "trazabilidad"
```

> GitHub dibuja el diagrama automáticamente. Para tu documento puedes hacer una
> captura, o pegar el bloque en https://mermaid.live y exportarlo como imagen.

## Tablas nuevas y su historia de usuario

| Tabla | Para qué | HU |
|-------|----------|----|
| `categorias` | Tabla maestra: clasificación de insumos (antes era un texto dentro del insumo) | HU-02 |
| `proveedores` | Datos del proveedor y conexión a su API | HU-06, HU-07 |
| `platos`, `recetas` | Carta y cantidad de cada insumo por porción | HU-03 |
| `pedido_detalles` | Platos de cada pedido (carrito del POS) con cantidad y precio de venta; `pedidos.producto` y `pedidos.cantidad` quedan como resumen | HU-03 |
| `movimientos` | Kardex: cada cambio de stock con motivo y referencia; también es el histórico que usa la IA | HU-02, HU-03, HU-05 |
| `alertas` | Alertas automáticas de stock mínimo y vencimiento | HU-04 |
| `ordenes_compra`, `orden_items` | Orden con proveedor, insumos, cantidades, total y respuesta del proveedor | HU-06, HU-07, HU-08 |
| `modelos_ia` | Versiones del modelo de machine learning: fecha, origen (inicio, botón o programado), datos usados, error frente a Holt-Winters y al promedio, decisión de activarlo, métricas, importancia y búsqueda de hiperparámetros (JSONB) y el modelo serializado (BYTEA). Un índice único parcial garantiza una sola versión activa | HU-05 |
| `orden_eventos` | Línea de tiempo: creada, aprobada, enviada, confirmada, recibida, errores de API | HU-09 |

Columnas nuevas: `inventario.categoria_id` (reemplaza al texto `categoria`; el
backend migra los datos solo), `inventario.fecha_vencimiento`, `inventario.proveedor_id`,
`pedidos.plato_id`, `pedidos.stock_descontado`, `reservas.demo` (reservas simuladas para
entrenar la IA; las personas reservadas por día son una variable del modelo); además el stock pasó a `NUMERIC`
para admitir cantidades como 0.25 kg.

## Trazabilidad

- **Kardex (`movimientos`)**: todo cambio de stock (venta, entrada, merma, ajuste, recepción,
  edición o anulación de un pedido) guarda tipo, cantidad, stock resultante, motivo,
  referencia (`PED-8`, `OC-…`), usuario y fecha.
- **Órdenes de compra (`orden_eventos`)**: cada paso con fecha, usuario y detalle (HU-09).
- **Pedidos**: no se borran; se anulan (`estado = 'Anulado'`, `anulado_en`, `anulado_por`) y
  sus insumos vuelven al stock con un registro en el kardex. También guardan quién los registró.
- **Usuario como llave foránea**: `movimientos.usuario_id`, `orden_eventos.usuario_id`,
  `ordenes_compra.creado_por_id`, `alertas.atendida_por_id`, `pedidos.creado_por_id`,
  `pedidos.anulado_por_id` y `modelos_ia.usuario_id` apuntan a `usuarios`. Un disparador de la base (`fijar_usuario_id`)
  las llena a partir del nombre; el nombre se conserva como texto histórico, así que si se
  elimina un usuario la llave queda en `NULL` pero el registro sigue diciendo quién fue.
- **Auditoría de tablas maestras (`auditoria`)**: el trigger `auditar_cambios()` registra cada
  alta, cambio o baja en `inventario`, `proveedores` y `categorias`: tabla, registro, acción,
  valores de antes y de después (al modificar, solo los campos que cambiaron), usuario y fecha.
  Funciona aunque el cambio se haga directo en pgAdmin (queda como `BD: postgres`). No guarda la
  API key (solo indica que cambió) ni los cambios de stock, que ya están en el kardex. El backend
  le pasa el usuario con `set_config('calsoft.usuario', …, true)` dentro de la transacción.

| Trigger | Tabla | Para qué |
|---------|-------|----------|
| `trg_*_usuario`, `trg_*_creado_por`, `trg_*_anulado_por`, `trg_*_atendida_por` | movimientos, orden_eventos, ordenes_compra, alertas, pedidos, auditoria, modelos_ia | Llenar la llave foránea al usuario |
| `trg_auditoria_inventario`, `trg_auditoria_proveedores`, `trg_auditoria_categorias` | tablas maestras | Registrar cada cambio en `auditoria` |

> Nota: en tu figura había una tabla `mesas`. En el sistema la mesa se guarda
> como número dentro de `pedidos` y `reservas`. Si la quieres como tabla aparte,
> hay que agregarla; el resto del documento no depende de ella.
