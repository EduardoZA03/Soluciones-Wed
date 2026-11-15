import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { ApiService } from '../../core/api.service';
import { AvisosService } from '../../core/avisos.service';
import { Pedido, Plato } from '../../core/modelos';

@Component({
  selector: 'app-cocina',
  imports: [],
  templateUrl: './cocina.html',
})
export class Cocina implements OnInit, OnDestroy {
  private readonly api = inject(ApiService);
  private readonly avisos = inject(AvisosService);
  private temporizador?: ReturnType<typeof setInterval>;

  protected readonly porPreparar = signal<Pedido[]>([]);
  protected readonly enPreparacion = signal<Pedido[]>([]);
  protected readonly platos = signal<Plato[]>([]);

  ngOnInit(): void {
    this.cargar();
    // Cargar la lista de platos para mostrar sus nombres correctamente en cocina
    this.api.platos(true).subscribe({ next: (p) => this.platos.set(p), error: () => {} });
    this.temporizador = setInterval(() => this.cargar(), 10000); // Actualiza cada 10 s
  }

  ngOnDestroy(): void {
    clearInterval(this.temporizador);
  }

  cargar(): void {
    this.api.pedidos(true).subscribe({
      next: (l) => {
        this.porPreparar.set(l.filter((p) => p.estado === 'Pendiente'));
        this.enPreparacion.set(l.filter((p) => p.estado === 'En cocina'));
      },
      error: (e) => this.avisos.errorHttp(e),
    });
  }

  avanzar(p: Pedido, nuevoEstado: string): void {
    this.api.cambiarEstadoPedido(p.id, nuevoEstado).subscribe({
      next: () => this.cargar(),
      error: (e) => this.avisos.errorHttp(e),
    });
  }

  protected getDetalles(p: any): any[] {
    return p.detalles || [];
  }

  protected getNombrePlato(d: any): string {
    if (d.producto) return d.producto;
    const plato = this.platos().find((p) => p.id === d.platoId);
    return plato ? plato.nombre : `Plato #${d.platoId}`;
  }
}