// Makes the disposable emulator trust the simulated Jellyfin server, as a phone trusts a public one. Lumo
// accepts no other server. Needs the root access of an emulator image without Google Play, and runs before
// Lumo's first connection to that server. The change is gone when the emulator stops.
import { execFile } from 'node:child_process';
import { join } from 'node:path';
import { promisify } from 'node:util';

export const jellyfinCertificate = 'jellyfin-cert';

export async function trustJellyfin({adb, shell, pkg, temp}) {
  const certificate = join(temp,jellyfinCertificate);
  // Android finds an authority by a file named after this hash of its subject.
  const {stdout} = await promisify(execFile)('openssl',['x509','-in',certificate,'-noout','-subject_hash_old']);
  const folder = '/data/local/tmp/lumo-test-authorities';
  await shell('mkdir','-p',folder);
  await adb('push',certificate,folder+'/'+stdout.trim()+'.0');
  // Android 14 moved its authorities into the Conscrypt module. Each app keeps its own view of the mounts,
  // which it takes from Zygote when it starts, so the running app needs the change as well.
  // Android 17 also wants proof that a certificate was logged publicly, which a test certificate cannot
  // have. It skips that check while it has no list of the public logs, as a phone that never got one does.
  await shell('su','0','sh','-c',`'
    rm -rf /data/misc/keychain/ct
    store=/apex/com.android.conscrypt/cacerts
    [ -d $store ] || store=/system/etc/security/cacerts
    chmod -R a+rX ${folder}
    chcon -R u:object_r:system_file:s0 ${folder}
    for pid in $(pidof zygote64 zygote ${pkg}); do
      nsenter -t $pid -m -- mount --bind ${folder} $store || exit 1
    done'`);
}
