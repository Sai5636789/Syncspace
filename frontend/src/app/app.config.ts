import { ApplicationConfig, inject, provideAppInitializer, provideBrowserGlobalErrorListeners, provideZoneChangeDetection } from '@angular/core';
import { provideRouter } from '@angular/router';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideAnimationsAsync } from '@angular/platform-browser/animations/async';
import { firstValueFrom } from 'rxjs';
import { routes } from './app.routes';
import { authInterceptor } from './core/interceptors/auth.interceptor';
import { AuthService } from './core/services/auth.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideZoneChangeDetection({ eventCoalescing: true }),
    provideRouter(routes),
    provideHttpClient(withInterceptors([authInterceptor])),
    provideAnimationsAsync(),
    // The session restore (refresh token → access token) must settle
    // BEFORE the first navigation runs. Previously the App component
    // restored asynchronously while the router already evaluated the
    // auth guard, so a hard reload on any guarded route bounced to
    // /login even with a valid refresh token. The initializer runs
    // exactly once; a failed restore just means "logged out".
    provideAppInitializer(() => {
      const auth = inject(AuthService);
      const restored = auth.restoreSession();
      if (!restored) {
        return Promise.resolve();
      }
      return firstValueFrom(restored).then(
        () => undefined,
        () => undefined,
      );
    }),
  ],
};
