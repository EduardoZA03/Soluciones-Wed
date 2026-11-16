import { Component, computed, input } from '@angular/core';

/**
 * Gráfico SVG de la predicción: consumo real de las últimas semanas, pronóstico y su rango probable.
 * Uso: <app-grafico-pronostico [historia]="p.historia" [pronostico]="p.pronostico" [banda]="p.banda" />
 */
@Component({
  selector: 'app-grafico-pronostico',
  template: `
    <svg [attr.viewBox]="'0 0 ' + W + ' ' + H" class="w-100" role="img"
         [attr.aria-label]="'Consumo real de ' + historia().length + ' días y pronóstico de ' + pronostico().length + ' días'">
      @for (g of d().guias; track g.y) {
        <line [attr.x1]="P" [attr.x2]="W - 8" [attr.y1]="g.y" [attr.y2]="g.y" stroke="currentColor" stroke-opacity="0.1" />
        <text [attr.x]="P - 6" [attr.y]="g.y + 4" text-anchor="end" font-size="11" fill="currentColor" fill-opacity="0.55">{{ g.valor }}</text>
      }
      <line [attr.x1]="d().xHoy" [attr.x2]="d().xHoy" y1="8" [attr.y2]="H - 22" stroke="currentColor" stroke-opacity="0.35" stroke-dasharray="3 3" />
      <text [attr.x]="d().xHoy + 4" y="18" font-size="11" fill="currentColor" fill-opacity="0.6">Hoy</text>
      <path [attr.d]="d().banda" fill="var(--bs-primary)" fill-opacity="0.15" />
      <polyline [attr.points]="d().real" fill="none" stroke="var(--bs-secondary-color)" stroke-width="2" />
      <polyline [attr.points]="d().pron" fill="none" stroke="var(--bs-primary)" stroke-width="2.5" stroke-dasharray="6 4" />
      <text [attr.x]="P" [attr.y]="H - 6" font-size="11" fill="currentColor" fill-opacity="0.6">hace {{ historia().length }} días</text>
      <text [attr.x]="W - 8" [attr.y]="H - 6" text-anchor="end" font-size="11" fill="currentColor" fill-opacity="0.6">+{{ pronostico().length }} días</text>
    </svg>
    <div class="d-flex flex-wrap gap-3 small text-body-secondary">
      <span><span class="d-inline-block align-middle me-1" style="width:18px;border-top:2px solid var(--bs-secondary-color)"></span>Consumo real</span>
      <span><span class="d-inline-block align-middle me-1" style="width:18px;border-top:2px dashed var(--bs-primary)"></span>Pronóstico</span>
      <span><span class="d-inline-block align-middle me-1 rounded" style="width:14px;height:10px;background:var(--bs-primary);opacity:.2"></span>Rango probable (95 %)</span>
    </div>
  `,
})
export class GraficoPronostico {
  readonly historia = input.required<number[]>();
  readonly pronostico = input.required<number[]>();
  readonly banda = input(0);

  protected readonly W = 640;
  protected readonly H = 200;
  protected readonly P = 40;

  protected readonly d = computed(() => {
    const h = this.historia().map(Number), f = this.pronostico().map(Number), b = Number(this.banda());
    const total = h.length + f.length;
    const max = Math.max(1, ...h, ...f.map((v) => v + b));
    const x = (i: number) => this.P + (i * (this.W - this.P - 8)) / Math.max(1, total - 1);
    const y = (v: number) => this.H - 22 - (Math.max(0, v) / max) * (this.H - 34);
    const real = h.map((v, i) => `${x(i)},${y(v)}`).join(' ');
    // El pronóstico arranca desde el último dato real para que la línea sea continua.
    const pron = [`${x(h.length - 1)},${y(h[h.length - 1] ?? 0)}`, ...f.map((v, i) => `${x(h.length + i)},${y(v)}`)].join(' ');
    const arriba = f.map((v, i) => `${x(h.length + i)},${y(v + b)}`);
    const abajo = f.map((v, i) => `${x(h.length + i)},${y(v - b)}`).reverse();
    const banda = f.length ? `M${arriba.join(' L')} L${abajo.join(' L')} Z` : '';
    const guias = [0, 0.5, 1].map((p) => ({ y: y(max * p), valor: Math.round(max * p * 10) / 10 }));
    return { real, pron, banda, guias, xHoy: x(h.length - 0.5) };
  });
}
