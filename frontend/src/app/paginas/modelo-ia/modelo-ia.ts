import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DatePipe, DecimalPipe } from '@angular/common';
import { RouterLink } from '@angular/router';
import { StatCard } from '../../compartido/stat-card';
import { ApiService } from '../../core/api.service';
import { AvisosService } from '../../core/avisos.service';
import { ResumenModelo } from '../../core/modelos';

/** Entrenamiento del modelo de machine learning: versiones, error, variables y reentrenamiento. */
@Component({
  selector: 'app-modelo-ia',
  imports: [StatCard, DecimalPipe, DatePipe, RouterLink],
  templateUrl: './modelo-ia.html',
})
export class ModeloIa implements OnInit {
  private readonly api = inject(ApiService);
  private readonly avisos = inject(AvisosService);

  protected readonly datos = signal<ResumenModelo | null>(null);
  protected readonly entrenando = signal(false);

  /** Error de los tres métodos en los mismos días de prueba, para las barras. */
  protected readonly comparacion = computed(() => {
    const a = this.datos()?.activo;
    if (!a) return [];
    const l = [
      { nombre: 'Gradient Boosting (ML)', error: a.errorModelo, tono: 'primary' },
      { nombre: 'Holt-Winters', error: a.errorHoltWinters, tono: 'secondary' },
      { nombre: 'Promedio de 4 semanas', error: a.errorPromedio, tono: 'secondary' },
    ];
    const max = Math.max(...l.map((x) => x.error), 1);
    return l.map((x) => ({ ...x, ancho: (100 * x.error) / max }));
  });

  protected readonly maxImportancia = computed(() =>
    Math.max(...(this.datos()?.importancia ?? []).map((i) => i.porcentaje), 1));

  ngOnInit(): void {
    this.cargar();
  }

  cargar(): void {
    this.api.modeloIa().subscribe({
      next: (d) => this.datos.set(d),
      error: (e) => this.avisos.errorHttp(e),
    });
  }

  reentrenar(): void {
    this.entrenando.set(true);
    this.api.entrenarModeloIa().subscribe({
      next: (v) => {
        this.entrenando.set(false);
        if (v.activo) this.avisos.exito(`Versión ${v.version} entrenada y activada (error ${v.errorModelo} %).`);
        else this.avisos.error(`Versión ${v.version} entrenada pero no se activó: ${v.decision}`);
        this.cargar();
      },
      error: (e) => { this.entrenando.set(false); this.avisos.errorHttp(e); },
    });
  }

  descargarDataset(): void {
    this.api.datasetModeloIa().subscribe({
      next: (b) => {
        const url = URL.createObjectURL(b);
        const a = document.createElement('a');
        a.href = url;
        a.download = `calsoft_dataset_${new Date().toISOString().slice(0, 10)}.csv`;
        a.click();
        URL.revokeObjectURL(url);
      },
      error: (e) => this.avisos.errorHttp(e),
    });
  }
}
