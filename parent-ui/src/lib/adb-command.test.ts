import test from 'node:test';
import assert from 'node:assert/strict';
import { adbHintToDeviceCommands, isDangerousAdbCommand, joinDeviceCommands } from './adb-command.ts';

test('adbHintToDeviceCommands strips host adb connect/shell prefixes and non-shell subcommands', () => {
  const input = [
    'adb connect 192.168.1.10:5555',
    'adb shell settings put secure enabled_accessibility_services com.studyontv.tv/com.studyontv.tv.WatchAccessibilityService',
    'adb shell settings put secure accessibility_enabled 1',
    'adb install -r app.apk',
    'dumpsys deviceidle whitelist +com.studyontv.tv',
  ].join('\n');

  const cmds = adbHintToDeviceCommands(input);
  assert.deepEqual(cmds, [
    'settings put secure enabled_accessibility_services com.studyontv.tv/com.studyontv.tv.WatchAccessibilityService',
    'settings put secure accessibility_enabled 1',
    'dumpsys deviceidle whitelist +com.studyontv.tv',
  ]);
  assert.equal(
    joinDeviceCommands(cmds),
    'settings put secure enabled_accessibility_services com.studyontv.tv/com.studyontv.tv.WatchAccessibilityService && settings put secure accessibility_enabled 1 && dumpsys deviceidle whitelist +com.studyontv.tv',
  );
});

test('isDangerousAdbCommand flags destructive commands while allowing read-only diagnostics', () => {
  assert.equal(isDangerousAdbCommand('pm list packages'), false);
  assert.equal(isDangerousAdbCommand('dumpsys window | grep mCurrentFocus'), false);
  assert.equal(isDangerousAdbCommand('getprop ro.build.version.release'), false);
  assert.equal(isDangerousAdbCommand('rm -rf /sdcard/Download'), true);
  assert.equal(isDangerousAdbCommand('reboot'), true);
  assert.equal(isDangerousAdbCommand('pm uninstall com.studyontv.tv'), true);
  assert.equal(isDangerousAdbCommand('am force-stop com.studyontv.tv'), true);
  assert.equal(isDangerousAdbCommand('pm list packages; reboot'), true);
});
