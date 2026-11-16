import { Component, OnInit, inject, signal } from '@angular/core';
import { DatePipe } from '@angular/common';
import { Paginacion } from '../../compartido/paginacion';
import { ApiService } from '../../core/api.service';
import { AvisosService } from '../../core/avisos.service';
import { Auditoria, Pagina } from '../../core/modelos';

/** Nombres legibles de las columnas que registra el trigger de auditoría. */
const CAMPOS: Record<string, string> = {
  producto: 'Nombre', nombre: 'Nombre', descripcion: 'Descripción', unidad: 'Unidad', stock: 'Stock',
  stock_minimo: 'Stock mínimo', precio: 'Precio', fecha_vencimiento: 'Vencimiento', categoria_id: 'Categoría (id)',
  proveedor_id: 'Proveedor (id)', ruc: 'RUC', telefono: 'Teléfono', email: 'Email', api_url: 'URL de la API',
  api_key: 'API key',
};

/** Historial de cambios en las tablas maestras: quién, cuándo y qué valores cambiaron. */
@Component({
  selector: 'app-auditoria',
  imports: [DatePipe, Paginacion],
  templateUrl: './auditoria.html',
})
export class AuditoriaPagina implements OnInit {
  private readonly api = inject(ApiService);
  private readonly avisos = inject(AvisosService);

  protected readonly tablas = [
    { valor: '', texto: 'Todas' }, { valor: 'inventario', texto: 'Insumos' },
    { valor: 'proveedores', texto: 'Proveedores' }, { valor: 'categorias', texto: 'Categorías' },
  ];
  protected readonly filtro = signal('');
  protected readonly pagina = signal<Pagina<Auditoria> | null>(null);
  protected readonly numeroPagina = signal(0);
  protected readonly cargando = signal(true);

  ngOnInit(): void {
    this.cargar();
  }

  filtrar(tabla: string): void {
    this.filtro.set(tabla);
    this.irA(0);
  }

  irA(pagina: number): void {
    this.numeroPagina.set(pagina);
    this.cargar();
  }

  private cargar(): void {
    this.api.auditoria(this.numeroPagina(), this.filtro() || undefined).subscribe({
      next: (p) => { this.pagina.set(p); this.cargando.set(false); },
      error: (e) => { this.avisos.errorHttp(e); this.cargando.set(false); },
    });
  }

  protected nombreTabla(tabla: string): string {
    return this.tablas.find((t) => t.valor === tabla)?.texto ?? tabla;
  }

  /** Nombre del registro afectado (lo guarda el trigger al momento del cambio). */
  protected nombreRegistro(a: Auditoria): string {
    const v = { ...(a.antes ?? {}), ...(a.despues ?? {}) };
    return a.registro ?? String(v['producto'] ?? v['nombre'] ?? '');
  }

  /** Al modificar: «campo: antes → después» solo de lo que cambió. */
  protected cambios(a: Auditoria): { campo: string; antes: string; despues: string }[] {
    if (a.accion !== 'Modificar') return [];
    return Object.keys(a.despues ?? {}).map((k) => ({
      campo: CAMPOS[k] ?? k,
      antes: this.texto(a.antes?.[k]),
      despues: this.texto(a.despues?.[k]),
    }));
  }

  private texto(v: unknown): string {
    if (v === '') return '(vacío)';
    return v === null || v === undefined ? '—' : String(v);
  }

  protected tonoAccion(accion: string): string {
    return accion === 'Crear' ? 'success' : accion === 'Eliminar' ? 'danger' : 'info';
  }
}
