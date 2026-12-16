// Verify an external VIEW intent on the disposable Android 17 emulator. The browser cannot
// connect out. A browser's first-run screen is enough to verify the exact address received.
import assert from 'node:assert/strict';

export async function checkBrowser({shell,tap,until,pkg}, label, url, action) {
  assert.equal(await shell('getprop','ro.kernel.qemu'),'1');
  assert.equal(await shell('getprop','ro.build.version.sdk'),'37');
  const handler = await shell('cmd','package','resolve-activity','--brief',
    '-a','android.intent.action.VIEW','-c','android.intent.category.BROWSABLE','-d',url);
  const browser = handler.split('\n').at(-1).split('/')[0];
  assert.match(browser,/^[a-z][\w.]+$/);
  assert(![pkg,'android'].includes(browser));
  const packages = await shell('cmd','package','list','packages','-U',browser);
  const uid = packages.split('\n').find(line=>line.startsWith('package:'+browser+' '))?.match(/uid:(\d+)/)?.[1];
  assert(Number(uid)>=10000);
  const rule = ['OUTPUT','-m','owner','--uid-owner',uid,'-j','REJECT'];
  const blocked = [];
  try {
    for (const tool of ['iptables','ip6tables']) {
      await shell('su','0',tool,'-w','3','-I',...rule);
      blocked.push(tool);
    }
    await tap(label);
    await until('external browser received '+label,async () => {
      const tasks = (await shell('dumpsys','activity','activities')).split('\n');
      return tasks.some(line=>line.includes('topResumedActivity=') && line.includes(' '+browser+'/')) &&
        tasks.some(line=>line.includes('act=android.intent.action.VIEW') &&
          line.includes('android.intent.category.BROWSABLE') && line.includes('dat='+url+' '));
    });
  } finally {
    await shell('am','force-stop',browser);
    for (const tool of blocked) await shell('su','0',tool,'-w','3','-D',...rule);
  }
  await shell('am','start','-W',...(action ? ['-a',action] : []),'-n',pkg+'/.MainActivity');
}
