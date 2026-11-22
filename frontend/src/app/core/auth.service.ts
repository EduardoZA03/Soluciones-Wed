import { HttpClient } from '@angular/common/http';
import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, tap } from 'rxjs';
import { AvisosService } from './avisos.service';
import { Sesion } from './modelos';

const CLAVE = 'calsoft.sesion';
/** Minutos antes del vencimiento en que se avisa al usuario. */
const AVISO_MINUTOS = 2;

/** Momento (ms) en que vence el token, leído de su campo "exp". El navegador lo lee, pero no puede verificar la firma. */
export function vencimientoDe(token: string | null | undefined): number | null {
  try {
    const carga = token?.split('.')[1];
    if (!carga) return null;
    const json = atob(carga.replace(/-/g, '+').replace(/_/g, '/'));
    const exp = JSON.parse(json).exp;
    return typeof exp === 'number' ? exp * 1000 : null;
  } catch {
    return null;
  }
}

/**
 * Sesión del usuario (HU-01). Guarda el token JWT que devuelve el backend
 * y los módulos que puede ver según su rol.
 *
 * El token dura poco y el backend lo renueva mientras se usa el sistema. Aquí se revisa su
 * vencimiento: se avisa poco antes de que expire y, si expira, se cierra la sesión.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly avisos = inject(AvisosService);
  private temporizadores: ReturnType<typeof setTimeout>[] = [];

  readonly sesion = signal<Sesion | null>(this.leer());
  readonly conectado = computed(() => this.sesion() !== null);
  readonly esAdministrador = computed(() => this.sesion()?.rol === 'Administrador');
  /** true cuando faltan menos de AVISO_MINUTOS para que venza la sesión. */
  readonly porVencer = signal(false);

  constructor() {
    // Cada vez que cambia el token se reprograman el aviso y el cierre por vencimiento.
    effect(() => this.programar(vencimientoDe(this.sesion()?.token)));
  }

  login(usuario: string, clave: string): Observable<Sesion> {
    return this.http.post<Sesion>('/api/auth/login', { usuario, clave }).pipe(
      tap((s) => this.guardar(s)),
    );
  }

  logout(motivo?: string): void {
    try {
      localStorage.removeItem(CLAVE);
    } catch {
      /* almacenamiento no disponible */
    }
    this.sesion.set(null);
    if (motivo) {
      this.avisos.error(motivo);
    }
    this.router.navigate(['/login']);
  }

  token(): string | null {
    return this.sesion()?.token ?? null;
  }

  /** true si el token ya venció (o no se puede leer su vencimiento). */
  vencido(): boolean {
    const vence = vencimientoDe(this.token());
    return vence === null || vence <= Date.now();
  }

  /** Reemplaza el token por el que renovó el backend (cabecera X-Token-Renovado). */
  reemplazarToken(token: string): void {
    const s = this.sesion();
    if (s && token !== s.token) {
      this.guardar({ ...s, token });
    }
  }

  /** Hace una llamada liviana para que el backend renueve el token. */
  seguirConectado(): void {
    this.http.get('/api/auth/yo').subscribe({ error: () => {} });
  }

  /** true si el rol del usuario puede usar el módulo (para el menú y las rutas). */
  puede(modulo: string): boolean {
    return this.sesion()?.modulos.includes(modulo) ?? false;
  }

  private programar(vence: number | null): void {
    this.temporizadores.forEach(clearTimeout);
    this.temporizadores = [];
    this.porVencer.set(false);
    if (vence === null) return;
    const falta = vence - Date.now();
    const aviso = falta - AVISO_MINUTOS * 60_000;
    if (aviso > 0) {
      this.temporizadores.push(setTimeout(() => this.porVencer.set(true), aviso));
    } else {
      this.porVencer.set(true);
    }
    this.temporizadores.push(setTimeout(
      () => this.logout('Tu sesión se cerró por inactividad. Vuelve a iniciar sesión.'), Math.max(falta, 0)));
  }

  private guardar(s: Sesion): void {
    try {
      localStorage.setItem(CLAVE, JSON.stringify(s));
    } catch {
      /* almacenamiento no disponible: la sesión dura hasta recargar */
    }
    this.sesion.set(s);
  }

  private leer(): Sesion | null {
    try {
      const guardada = localStorage.getItem(CLAVE);
      const s = guardada ? (JSON.parse(guardada) as Sesion) : null;
      // Una sesión guardada con el token ya vencido no se restaura.
      const vence = vencimientoDe(s?.token);
      return s && vence !== null && vence > Date.now() ? s : null;
    } catch {
      return null;
    }
  }
}
