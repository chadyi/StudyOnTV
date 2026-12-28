import assert from 'node:assert/strict';
import test from 'node:test';
import {
  isOverlayFallbackMode,
  shouldExitOverlayAdminOnBack,
  shouldPersistOverlaySession,
  shouldRestoreOverlaySession,
} from './overlay-fallback.ts';

test('isOverlayFallbackMode only activates on explicit overlay_fallback=1 query', () => {
  assert.equal(isOverlayFallbackMode('?overlay_fallback=1'), true);
  assert.equal(isOverlayFallbackMode('?a=1&overlay_fallback=1'), true);
  assert.equal(isOverlayFallbackMode('?overlay_fallback=0'), false);
  assert.equal(isOverlayFallbackMode(''), false);
});

test('overlay fallback mode never auto-restores or persists remembered local tokens', () => {
  assert.equal(shouldRestoreOverlaySession('?overlay_fallback=1'), false);
  assert.equal(shouldPersistOverlaySession('?overlay_fallback=1'), false);
  assert.equal(shouldRestoreOverlaySession(''), true);
  assert.equal(shouldPersistOverlaySession(''), true);
});

test('shouldExitOverlayAdminOnBack exits at root admin route and steps back on sub-routes', () => {
  assert.equal(shouldExitOverlayAdminOnBack('/admin/', '', 1), true);
  assert.equal(shouldExitOverlayAdminOnBack('/admin/', '#/remote', 2), true);
  assert.equal(shouldExitOverlayAdminOnBack('/admin/', '#/settings', 2), false);
  assert.equal(shouldExitOverlayAdminOnBack('/admin/', '', 3), false);
});
