import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { AuthService } from './core/auth.service';
import { AvisosService } from './core/avisos.service';

/** Componente raíz: las páginas, los avisos flotantes de éxito / error y el aviso de sesión por vencer. */
@Component({
  selector: 'app-root',
  imports: [RouterOutlet],
  templateUrl: './app.html',
})
export class App {
  protected readonly avisos = inject(AvisosService);
  protected readonly auth = inject(AuthService);
}
