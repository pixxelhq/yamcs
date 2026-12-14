import { Pipe, PipeTransform } from '@angular/core';
import { User } from '../User';

/**
 * Whether the user may see any bucket: through ManageAnyBucket, or a
 * ReadBucket or ManageBucket privilege on some bucket (as BucketsApi checks).
 *
 * A user's own bucket (user.<name>) is not considered: it exists only if an
 * administrator created it.
 */
@Pipe({
  name: 'mayAccessStorage',
})
export class MayAccessStoragePipe implements PipeTransform {
  transform(user: User | null | undefined): boolean {
    if (!user) {
      return false;
    }
    return (
      user.hasSystemPrivilege('ManageAnyBucket') ||
      user.hasAnyObjectPrivilegeOfType('ReadBucket') ||
      user.hasAnyObjectPrivilegeOfType('ManageBucket')
    );
  }
}
