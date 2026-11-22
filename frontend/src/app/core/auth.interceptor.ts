import { HttpErrorResponse, HttpInterceptorFn, HttpResponse } from '@angular/common/http';
import { inject } from '@angular/core';
import { catchError, tap, throwError } from 'rxjs';
import { AuthService } from './auth.service';

/** Cabecera en la que el backend devuelve el token renovado. */
const CABECERA_RENOVADO = 'X-Token-Renovado';
const SESION_VENCIDA = 'Tu sesión venció. Vuelve a iniciar sesión.';

/**
 * Agrega "Authorization: Bearer <token>" a cada llamada a la API.
 * - Antes de enviar: si el token ya venció, cierra la sesión sin llamar al backend.
 * - Al recibir: si el backend renovó el token, guarda el nuevo.
 * - Si el backend responde 401 (token vencido o inválido), cierra la sesión.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const token = auth.token();
  const esApi = req.url.startsWith('/api/') && !req.url.endsWith('/auth/login');

  if (token && esApi && auth.vencido()) {
    auth.logout(SESION_VENCIDA);
    return throwError(() => new HttpErrorResponse({ status: 401, url: req.url, error: { mensaje: SESION_VENCIDA } }));
  }

  const peticion = token && esApi ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req;
  return next(peticion).pipe(
    tap((evento) => {
      const nuevo = evento instanceof HttpResponse ? evento.headers.get(CABECERA_RENOVADO) : null;
      if (nuevo) {
        auth.reemplazarToken(nuevo);
      }
    }),
    catchError((error: HttpErrorResponse) => {
      if (error.status === 401 && esApi && auth.conectado()) {
        auth.logout(SESION_VENCIDA);
      }
      return throwError(() => error);
    }),
  );
};
