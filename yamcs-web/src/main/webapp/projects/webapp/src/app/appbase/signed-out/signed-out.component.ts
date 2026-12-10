import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { AuthService, WebappSdkModule } from '@yamcs/webapp-sdk';
import { OopsComponent } from '../oops/oops.component';

@Component({
  templateUrl: './signed-out.component.html',
  styleUrl: './signed-out.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [OopsComponent, WebappSdkModule],
})
export class SignedOutComponent {
  private authService = inject(AuthService);

  // byUser: the user signed out of Yamcs, and the session at the identity
  // provider was left alone. Else the session was ended by the server.
  private state = (history.state ?? {}) as { next?: string; byUser?: boolean };

  readonly byUser = this.state.byUser === true;

  signIn() {
    this.authService.redirectToLogin(this.state.next || '/');
  }
}
