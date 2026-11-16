import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { DecimalPipe } from '@angular/common';
import { FormArray, FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Modal } from '../../compartido/modal';
import { Paginacion } from '../../compartido/paginacion';
import { StatCard } from '../../compartido/stat-card';
import { ApiService } from '../../core/api.service';
import { AvisosService } from '../../core/avisos.service';
import { ESTADOS_PEDIDO, Pagina, Pedido, Plato, ResumenPedidos, tono } from '../../core/modelos';

/** POS: pedidos (ventas) con soporte para múltiples ítems y carrito. */
@Component({
  selector: 'app-pedidos',
  imports: [ReactiveFormsModule, Modal, StatCard, DecimalPipe, Paginacion],
  templateUrl: './pedidos.html',
})
export class Pedidos implements OnInit {
  private readonly api = inject(ApiService);
  private readonly avisos = inject(AvisosService);
  private readonly fb = inject(FormBuilder).nonNullable;
  protected readonly tono = tono;
  protected readonly estados = ESTADOS_PEDIDO;

  /** Página actual (paginación en el servidor) y totales de todos los pedidos. */
  protected readonly pagina = signal<Pagina<Pedido> | null>(null);
  protected readonly numeroPagina = signal(0);
  protected readonly totales = signal<ResumenPedidos | null>(null);
  protected readonly platos = signal<Plato[]>([]);
  protected readonly filtroMesero = signal('Todos');
  protected readonly modalAbierto = signal(false);
  protected readonly cargando = signal(true);
  protected readonly editandoId = signal<number | null>(null);

  protected readonly meseros = computed(() => this.totales()?.meseros ?? []);
  protected readonly visibles = computed(() => this.pagina()?.contenido ?? []);

  protected readonly resumen = computed(() => {
    const e = this.totales()?.porEstado ?? {};
    const n = (k: string) => e[k] ?? 0;
    return {
      total: n('Pendiente') + n('En cocina') + n('Entregado'),
      pendientes: n('Pendiente'),
      cocina: n('En cocina'),
      entregados: n('Entregado'),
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

  /** Pide al servidor solo la página actual, con el filtro de mesero. */
  cargar(): void {
    const mesero = this.filtroMesero() === 'Todos' ? undefined : this.filtroMesero();
    this.api.pedidosPagina(this.numeroPagina(), { mesero }).subscribe({
      next: (p) => {
        // Si la página quedó vacía (p. ej. tras anular el último), vuelve a la anterior.
        if (p.contenido.length === 0 && p.pagina > 0) {
          this.irA(p.pagina - 1);
          return;
        }
        this.pagina.set(p);
        this.cargando.set(false);
      },
      error: (e: any) => { this.avisos.errorHttp(e); this.cargando.set(false); },
    });
    this.api.pedidosResumen().subscribe({ next: (r) => this.totales.set(r), error: () => {} });
  }

  irA(pagina: number): void {
    this.numeroPagina.set(pagina);
    this.cargar();
  }

  filtrarMesero(mesero: string): void {
    this.filtroMesero.set(mesero);
    this.irA(0);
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

  anular(p: Pedido): void {
    if (!confirm(`¿Anular el pedido de ${p.cliente}? Sus insumos volverán al stock y quedará registrado.`)) {
      return;
    }
    this.api.anularPedido(p.id).subscribe({
      next: (r) => { this.avisos.exito(r.mensaje); this.cargar(); },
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