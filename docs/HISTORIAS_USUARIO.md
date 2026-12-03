# Historias de usuario — cómo las cumple el sistema

Correspondencia entre la Tabla 7 del documento *"Sistema web de gestión de
inventario con inteligencia artificial e interoperabilidad con proveedores:
caso restaurante La Crianza Arequipeña"* y el código (Angular + Spring Boot).

Rutas de código: backend en `backend/src/main/java/com/calsoft/…`,
frontend en `frontend/src/app/…`.

| HU | Historia | Backend (Spring Boot) | Frontend (Angular) | Cómo probarla |
|----|----------|-----------------------|--------------------|---------------|
| **HU-01** | Iniciar sesión según rol y ver solo sus funciones | `AuthController`, `seguridad/JwtService`, `seguridad/SecurityConfig`, `seguridad/Roles` | `paginas/login`, `core/auth.service.ts`, `core/guards.ts`, menú en `layout/shell` | Crear un usuario con rol *Almacén* en **Usuarios** y entrar con él: el menú cambia y la API responde 403 a lo que no le corresponde. Credenciales incorrectas muestran mensaje. |
| **HU-02** | Consultar stock actualizado, buscar y filtrar | `InsumoController`, `servicio/InventarioService` | `paginas/insumos`, `paginas/kardex` | Buscar por nombre, filtrar por categoría o estado. Registrar *Entrada*, *Merma* o *Ajuste* con el botón de movimiento y verlo en **Kardex**. |
| **HU-03** | Descontar insumos al vender en el POS, según receta y sin duplicar | `PedidoController`, `InventarioService.registrarPedido` (transacción) | `paginas/pedidos`, `paginas/carta` | Registrar "Rocoto relleno × 2": el aviso indica lo descontado y el Kardex muestra las SALIDAS `PED-n`. `pedidos.stock_descontado` evita procesar dos veces; si falta stock no se guarda nada. |
| **HU-04** | Alertas de stock mínimo y vencimiento; marcar como atendida | `servicio/AlertaService` (INSERT…SELECT con índice único parcial), `AlertaController` | `paginas/alertas`, contador en el menú | "Pollo entero" vence en 2 días → alerta. Una *Merma* que deje un insumo en su mínimo → alerta de stock. Las de stock se cierran solas al reponer. |
| **HU-05** | Predicción de reposición con IA (histórico + estacionalidad), aceptar o ajustar | `servicio/PrediccionService`, `ModeloIaService`, `ModeloML`, `PrediccionController`, `ModeloIaController` | `paginas/prediccion`, `paginas/modelo-ia` | Cambiar el periodo (7/14/30 días), ajustar cantidades y pulsar **Generar órdenes de compra**. En **Entrenamiento IA**, pulsar **Reentrenar ahora** y ver la versión nueva. |
| **HU-06** | Generar y aprobar una orden desde una alerta, editable antes de aprobar | `servicio/OrdenService`, `OrdenController`, `AlertaController` | `paginas/alertas`, `paginas/orden` | **Generar orden** en una alerta → Borrador con la cantidad de la IA; editar cantidades/precios; solo el Administrador ve **Aprobar y enviar**. |
| **HU-07** | Enviar la orden al proveedor por API; guardar respuesta o error | `integracion/ProveedorApiCliente` (RestClient), `controlador/ProveedorSimuladoController` | `paginas/orden`, `paginas/proveedores` | Al aprobar: *Enviada* (POST JSON) → *Confirmada* con N° y fecha. Para ver un error: en **Proveedores** pon la URL `http://localhost:9/api` → la línea de tiempo registra *Error API* y aparece **Reintentar envío**. |
| **HU-08** | Recepción por QR / código de barras validando cantidades | `QrController` (ZXing), `OrdenService.recibir` | `paginas/recepcion` (html5-qrcode) | La orden confirmada muestra su QR. En **Recepción**: cámara, lectora USB o escribir el código. Si algo no coincide → *Recibida con incidencia*. |
| **HU-09** | Trazabilidad de cada orden | `OrdenCompra.eventos` (tabla `orden_eventos`) | `paginas/orden` | Línea de tiempo: Borrador → Aprobada → Enviada → Confirmada → Recibida (o errores), con usuario y hora. |

## Tablas maestras (requisito del avance T2)

| Maestra | Entidad | Repositorio | Servicio | Controlador | Pantalla |
|---------|---------|-------------|----------|-------------|----------|
| Categorías | `modelo/Categoria` | `CategoriaRepository` | `CategoriaService` | `CategoriaController` | `paginas/categorias` |
| Proveedores | `modelo/Proveedor` | `ProveedorRepository` | `ProveedorService` | `ProveedorController` | `paginas/proveedores` |
| Insumos | `modelo/Insumo` | `InsumoRepository` | `InventarioService` | `InsumoController` | `paginas/insumos` |

## Componentes de la solución (Tabla 6 del documento)

| Componente | Requisito | Implementación |
|------------|-----------|----------------|
| Registro de consumo integrado al POS | Interoperabilidad | Pedidos (POS) + recetas → movimientos SALIDA automáticos |
| Predicción de reposición | Inteligencia artificial | Modelo de machine learning (Gradient Boosting, Smile) entrenado con el kardex y versionado, comparado con Holt-Winters y otros modelos de series de tiempo |
| Alertas de stock | Funcional | Alertas automáticas de stock mínimo y vencimiento |
| Integración con proveedor | Interoperabilidad | API REST JSON + proveedor simulado |
| Recepción de insumos | Funcional | QR con ZXing; lectura con cámara o lectora USB |
| Dashboard de reportes | Funcional | Consumo, mermas, órdenes y proyección de compras |

## Sobre el módulo de IA

La predicción combina un **modelo de machine learning entrenado** con modelos estadísticos de
series de tiempo, y para cada insumo usa el que menos se equivocó en días que no vio.

### Modelo de machine learning (`ModeloML`, `ModeloIaService`)

- **Dataset**: una fila por insumo y día con las salidas del kardex (hasta 3 años). Variables:
  insumo, día de la semana, día del mes, mes, día de pago (quincena o fin de mes), feriado
  nacional (`Calendario`, incluye Jueves y Viernes Santo), **personas con reserva de mesa** ese
  día (tabla `reservas`, sin las canceladas), consumo de hace 7 y 14 días, promedio de la última
  semana y tendencia. El consumo se divide entre el consumo medio de las 4 semanas anteriores,
  así un solo modelo sirve para insumos de distinto volumen. Se descarga en CSV.
- **Reservas al pronosticar**: los primeros 7 días usan las reservas ya registradas; para los
  días más lejanos (todavía sin reservas) se usa el promedio de ese día de la semana en las 4
  semanas anteriores. La validación aplica la misma regla, así que su error es realista.
- **Algoritmo**: **Gradient Boosting** de **Smile 3.1.1** (librería de machine learning en
  Java), semilla fija.
- **Validación por cortes (rolling origin)**: 3 bloques de 14 días (los últimos 42 días). Para
  cada bloque se entrena sin él ni lo posterior, se pronostica día por día y se mide el WAPE de
  los 42 días juntos. En esos mismos días se miden Holt-Winters y el promedio de 4 semanas.
- **Búsqueda de hiperparámetros**: se validan 3 combinaciones (300 árboles/8 hojas/0.08,
  400/16/0.05, 600/32/0.03) y se elige la de menor error. Los 9 entrenamientos corren en
  paralelo; con la semilla, el resultado es siempre el mismo.
- **Versiones** (tabla `modelos_ia`): luego se entrena con todo y se guarda serializado. La
  versión nueva se activa solo si le gana al promedio simple y no empeora más de un 10 % frente
  a la activa. Se entrena al arrancar si no hay modelo, **cada noche** (`calsoft.ia.cron`,
  `0 0 3 * * *`; `-` lo desactiva) y con el botón **Reentrenar ahora**.
- **Pantalla** `/modelo-ia`: versión activa, error frente a Holt-Winters y promedio,
  importancia de cada variable, búsqueda de hiperparámetros, error por insumo e historial.
- Si cambian las variables (versión nueva del sistema), la versión activa se retira sola al
  arrancar y se entrena una compatible.

### Modelos estadísticos y ranking (`Pronostico`, `PrediccionService`)

Para cada insumo, con las últimas 8 semanas:

1. **Entrena** Holt-Winters aditivo (α, β amortiguada, γ semanal), suavizado exponencial y dos
   referencias simples (*promedio de 4 semanas* e *ingenuo estacional*), cada uno con sus mejores
   parámetros.
2. **Evalúa** todos, junto con el modelo de machine learning, en las 2 últimas semanas sin
   haberlas visto. Gana el de menor error.
3. **Pronostica** 7, 14 o 30 días con el ganador, con un **rango probable del 95 %**.
4. **Sugiere comprar**: consumo estimado + colchón − stock actual. El colchón es el mayor entre
   el stock mínimo y el **stock de seguridad** (1.65 × desviación del error × √2 días de entrega).
5. **Confianza** según el error del backtesting (Alta < 25 %, Media < 45 %).

Pruebas unitarias: `PronosticoTest` y `ModeloMLTest` (el modelo le gana a Holt-Winters cuando
hay días de pago y cuando hay reservas, aprende que ambas importan, usa las reservas típicas para
días lejanos, la validación elige la combinación de menor error y da lo mismo en paralelo,
guarda y carga sin cambiar sus predicciones, calendario peruano). Se ejecutan con `mvn test`.

**Datos**: el histórico es **simulado** (`Consumo histórico (datos demo)`, referencia `HIST`):
3 años de consumo con patrón semanal, crecimiento de 8 % al año, +20 % en días de pago, +35 % en
feriados, temporada (bebidas más en verano; papas y rocoto más en invierno), reservas (+1.5 % por
cada persona sobre lo esperado ese día) y ruido de ±12 %. También ~3300 **reservas demo**
(`reservas.demo = TRUE`, grupos de 2 a 8 personas, a veces eventos de 15 a 30, 6 % canceladas)
hasta una semana adelante. La agenda de Reservas lista desde hace 7 días; las antiguas quedan
como historial para la IA.
Mientras `calsoft.demo.historial=true`, al arrancar se completan los días que faltan hasta ayer.
Las ventas reales del POS se suman al histórico; cuando el restaurante use el sistema de verdad,
poner `calsoft.demo.historial=false` y el modelo se reentrenará cada noche con sus datos reales.
