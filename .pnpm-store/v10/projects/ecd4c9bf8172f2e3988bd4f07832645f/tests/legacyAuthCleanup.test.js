import test from 'node:test';
import assert from 'node:assert/strict';
import { cleanupLegacyAuth } from '../src/config/legacyAuthCleanup.js';

function storage(entries, blocked = '') {
  const data = new Map(Object.entries(entries));
  return {
    get length() { return data.size; },
    key: i => [...data.keys()][i],
    getItem: key => data.get(key) ?? null,
    removeItem: key => { if (key === blocked) throw Error('secret'); data.delete(key); },
  };
}
test('removes credentials in both stores while preserving unrelated preferences', () => {
  const host = {
    localStorage: storage({ 'msal.account': 'secret', project: 'keep', accessToken: 'secret' }),
    sessionStorage: storage({ 'x-refreshtoken-y': 'secret', user: 'old' }),
  };
  assert.deepEqual(cleanupLegacyAuth(host), { removed: 4, remaining: 0, unavailable: 0, verified: true });
  assert.equal(host.localStorage.getItem('project'), 'keep');
});
test('detects failed deletion and continues cleaning other keys', () => {
  const result = cleanupLegacyAuth({ localStorage: storage({ 'msal.a': 'secret', idToken: 'secret' }, 'msal.a'), sessionStorage: storage({}) });
  assert.deepEqual(result, { removed: 1, remaining: 1, unavailable: 0, verified: false });
  assert.ok(!JSON.stringify(result).includes('secret'));
});
test('storage denial is unverified rather than successful', () => {
  const result = cleanupLegacyAuth({ get localStorage() { throw Error('blocked'); }, sessionStorage: storage({}) });
  assert.equal(result.verified, false);
  assert.equal(result.unavailable, 1);
});
