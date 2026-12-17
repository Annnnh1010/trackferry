import { test } from 'node:test';
import assert from 'node:assert/strict';
import { resolveSessionCapabilities, shouldShowUsernameField, visibleSettingGroups } from '../src/permissions.ts';
import type { Session } from '../src/api.ts';

test('登录页用户名框仅在 multi_user 为真时显示', () => {
  assert.equal(shouldShowUsernameField(null), false);
  assert.equal(shouldShowUsernameField({ multi_user: false }), false);
  assert.equal(shouldShowUsernameField({ multi_user: true }), true);
});

test('设置页按角色显示分组：管理员完整、无闹钟成员精简、有闹钟授权成员含闹钟', () => {
  const adminGroups = visibleSettingGroups(true, true);
  const adminKeys = adminGroups.flatMap(([, items]) => items.map(([k]) => k));
  assert.ok(adminKeys.includes('feiniu'));
  assert.ok(adminKeys.includes('xiaomi'));
  assert.ok(adminKeys.includes('family'));
  assert.ok(adminKeys.includes('password'));
  assert.ok(adminKeys.includes('about'));

  const memberNoAlarm = visibleSettingGroups(false, false);
  const memberNoAlarmKeys = memberNoAlarm.flatMap(([, items]) => items.map(([k]) => k));
  assert.deepEqual(memberNoAlarmKeys, ['quality', 'connection', 'me', 'password', 'about']);

  const memberWithAlarm = visibleSettingGroups(false, true);
  const memberWithAlarmKeys = memberWithAlarm.flatMap(([, items]) => items.map(([k]) => k));
  assert.deepEqual(memberWithAlarmKeys, ['quality', 'connection', 'me', 'password', 'alarms', 'about']);
});

test('会话权限解析：管理员全部放行，成员仅能管被授权音箱闹钟', () => {
  const adminSess: Session = {
    setup_required: false,
    authenticated: true,
    multi_user: true,
    user: { id: 1, username: 'admin', name: '管理员', role: 'admin' },
    can: { settings: true, alarm_devices: '*', manage_lists: 'all' },
    build: { version: 'test', commit: 'abc' },
  };
  const adminInfo = resolveSessionCapabilities(adminSess);
  assert.equal(adminInfo.isAdmin, true);
  assert.equal(adminInfo.canSettings, true);
  assert.equal(adminInfo.canManageSpeakerAlarm('any-speaker'), true);

  const memberSess: Session = {
    setup_required: false,
    authenticated: true,
    multi_user: true,
    user: { id: 2, username: 'mama', name: '妈妈', role: 'member' },
    can: { settings: false, alarm_devices: ['spk-bedroom'], manage_lists: 'some' },
    build: { version: 'test', commit: 'abc' },
  };
  const memberInfo = resolveSessionCapabilities(memberSess);
  assert.equal(memberInfo.isAdmin, false);
  assert.equal(memberInfo.canSettings, false);
  assert.equal(memberInfo.canManageAnyAlarm, true);
  assert.equal(memberInfo.canManageSpeakerAlarm('spk-bedroom'), true);
  assert.equal(memberInfo.canManageSpeakerAlarm('spk-living'), false);
});
