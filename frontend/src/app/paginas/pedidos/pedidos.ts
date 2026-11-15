import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Modal } from '../../compartido/modal';
import { StatCard } from '../../compartido/stat-card';
import { ApiService } from '../../core/api.service';
import { AvisosService } from '../../core/avisos.service';
import { ESTADOS_PEDIDO, Pedido, Plato, tono } from '../../core/modelos';

/** POS: pedidos (ventas) con soporte para múltiples ítems y carrito. */
@Component({
  selector: 'app-pedidos',
  imports: [ReactiveFormsModule, Modal, StatCard, DecimalPipe],
  templateUrl: './pedidos.html',
})
export class Pedidos implements OnInit {
  private readonly api = inject(ApiService);
  private readonly avisos = inject(AvisosService);
  private readonly fb = inject(FormBuilder).nonNullable;
  protected readonly tono = tono;
  protected readonly estados = ESTADOS_PEDIDO;

  protected readonly pedidos = signal<Pedido[]>([]);
  protected readonly platos = signal<Plato[]>([]);
  protected readonly filtroMesero = signal('Todos');
  protected readonly modalAbierto = signal(false);
  protected readonly cargando = signal(true);
  protected readonly editandoId = signal<number | null>(null);

  protected readonly meseros = computed(() => [...new Set(this.pedidos().map((p) => p.mesero))].sort());
  protected readonly visibles = computed(() =>
    this.filtroMesero() === 'Todos' ? this.pedidos() : this.pedidos().filter((p) => p.mesero === this.filtroMesero()));
  
  protected readonly resumen = computed(() => {
    const l = this.pedidos();
    return {
      total: l.length,
      pendientes: l.filter((p) => p.estado === 'Pendiente').length,
      cocina: l.filter((p) => p.estado === 'En cocina').length,
      entregados: l.filter((p) => p.estado === 'Entregado').length,
    };
  });

  protected readonly form = this.fb.group({
    cliente: ['', Validators.required],
    mesero: ['', Validators.required],
    mesa: this.fb.control<number | null>(null, [Validators.required, Validators.min(1)]),
    estado: ['Pendiente'],
    detalles: this.fb.array([], Validators.required),
  });

  get detalles(): FormArray {
    return this.form.get('detalles') as FormArray;
  }

  ngOnInit(): void {
    this.cargar();
    this.api.platos(true).subscribe({ next: (p) => this.platos.set(p), error: () => {} });
  }

  cargar(): void {
    this.api.pedidos().subscribe({
      next: (l) => { this.pedidos.set(l); this.cargando.set(false); },
      error: (e: any) => { this.avisos.errorHttp(e); this.cargando.set(false); },
    });
  }

  nuevo(): void {
    this.editandoId.set(null);
    this.detalles.clear();
    this.form.reset({ cliente: '', mesero: '', mesa: null, estado: 'Pendiente' });
    this.agregarItem();
    this.modalAbierto.set(true);
  }

  agregarItem(platoId: number | null = null, cantidad: number = 1): void {
    const itemGroup = this.fb.group({
      platoId: this.fb.control<number | null>(platoId, Validators.required),
      cantidad: [cantidad, [Validators.required, Validators.min(1)]],
    });
    this.detalles.push(itemGroup);
  }

  removerItem(index: number): void {
    if (this.detalles.length > 1) {
      this.detalles.removeAt(index);
    } else {
      this.avisos.errorHttp({ error: { mensaje: 'El pedido debe tener al menos un plato o adicional.' } } as any);
    }
  }

  editar(p: Pedido): void {
    this.editandoId.set(p.id);
    this.detalles.clear();
    
    const pAny = p as any;
    if (pAny.detalles && pAny.detalles.length > 0) {
      pAny.detalles.forEach((d: any) => {
        this.agregarItem(d.platoId, d.cantidad);
      });
    } else {
      this.agregarItem(pAny.platoId, pAny.cantidad);
    }

    this.form.patchValue({
      cliente: p.cliente,
      mesero: p.mesero,
      mesa: p.mesa,
      estado: p.estado,
    });
    this.modalAbierto.set(true);
  }

  registrar(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const datos = this.form.getRawValue();
    const id = this.editandoId();

    const peticion = id 
      ? this.api.actualizarPedido(id, datos)
      : this.api.crearPedido(datos);

    peticion.subscribe({
      next: (r: any) => { 
        this.avisos.exito(r?.mensaje || 'Operación realizada con éxito'); 
        this.modalAbierto.set(false); 
        this.cargar(); 
      },
      error: (e: any) => this.avisos.errorHttp(e),
    });
  }

  cambiar(p: Pedido): void {
    this.api.cambiarEstadoPedido(p.id).subscribe({ next: () => this.cargar(), error: (e: any) => this.avisos.errorHttp(e) });
  }

  eliminar(p: Pedido): void {
    if (!confirm(`¿Eliminar el pedido de ${p.cliente}?`)) {
      return;
    }
    this.api.eliminarPedido(p.id).subscribe({
      next: () => { this.avisos.exito('Pedido eliminado'); this.cargar(); },
      error: (e: any) => this.avisos.errorHttp(e),
    });
  }

  invalido(campo: keyof typeof this.form.controls): boolean {
    const c = this.form.controls[campo];
    return c.invalid && c.touched;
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