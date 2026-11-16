import { Component, computed, input, output } from '@angular/core';
import { Pagina } from '../core/modelos';

/**
 * Controles de paginación en el servidor: «Mostrando 11–20 de 57» y botones de página.
 * Uso: <app-paginacion [datos]="pagina()" (cambiar)="irA($event)" />
 */
@Component({
  selector: 'app-paginacion',
  template: `
    @if (datos(); as d) {
      @if (d.totalElementos > 0) {
        <div class="d-flex flex-wrap justify-content-between align-items-center gap-2 px-4 py-3 border-top">
          <span class="small text-body-secondary">
            Mostrando {{ d.pagina * d.tamano + 1 }}–{{ d.pagina * d.tamano + d.contenido.length }} de {{ d.totalElementos }}
          </span>
          @if (d.totalPaginas > 1) {
            <nav aria-label="Paginación">
              <ul class="pagination pagination-sm mb-0">
                <li class="page-item" [class.disabled]="d.pagina === 0">
                  <button type="button" class="page-link" (click)="cambiar.emit(d.pagina - 1)" aria-label="Página anterior">«</button>
                </li>
                @for (n of numeros(); track $index) {
                  @if (n === null) {
                    <li class="page-item disabled"><span class="page-link">…</span></li>
                  } @else {
                    <li class="page-item" [class.active]="n === d.pagina">
                      <button type="button" class="page-link" (click)="cambiar.emit(n)">{{ n + 1 }}</button>
                    </li>
                  }
                }
                <li class="page-item" [class.disabled]="d.pagina >= d.totalPaginas - 1">
                  <button type="button" class="page-link" (click)="cambiar.emit(d.pagina + 1)" aria-label="Página siguiente">»</button>
                </li>
              </ul>
            </nav>
          }
        </div>
      }
    }
  `,
})
export class Paginacion {
  readonly datos = input<Pagina<unknown> | null>(null);
  /** Número de página pedida (desde 0). */
  readonly cambiar = output<number>();

  /** Primera, última y las vecinas de la actual; null = «…». */
  protected readonly numeros = computed(() => {
    const d = this.datos();
    if (!d) return [];
    const total = d.totalPaginas, actual = d.pagina;
    const lista: (number | null)[] = [];
    for (let n = 0; n < total; n++) {
      if (n === 0 || n === total - 1 || Math.abs(n - actual) <= 1) {
        lista.push(n);
      } else if (lista[lista.length - 1] !== null) {
        lista.push(null);
      }
    }
    return lista;
  });
}
