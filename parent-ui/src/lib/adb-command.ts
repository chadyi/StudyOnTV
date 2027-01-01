// 把电脑端「adb 命令提示」转成设备端 shell 可执行命令：
// - `adb connect …`：主机侧连设备，面板已直连设备，无需它 → 丢弃
// - `adb shell X`：等价于在设备上执行 X → 取 X
// - 其余 `adb …` 子命令（install/push/pull 等）：非设备 shell 可执行 → 丢弃
// - 裸命令（已无 adb 前缀）：原样保留
export function adbHintToDeviceCommands(text: string): string[] {
  const out: string[] = [];
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (!line) continue;
    if (/^adb connect\b/.test(line)) continue;
    if (/^adb shell\s+/.test(line)) {
      out.push(line.replace(/^adb shell\s+/, ''));
      continue;
    }
    if (/^adb\s/.test(line)) continue;
    out.push(line);
  }
  return out;
}

/** 合并多条设备 shell 命令，使用 `&&` 兼容 Android 5/6 adbd 单行执行并在首条失败时中止。 */
export function joinDeviceCommands(commands: string[]): string {
  return commands.map(cmd => cmd.trim()).filter(Boolean).join(' && ');
}

const DANGEROUS_ADB_PATTERNS: RegExp[] = [
  /(^|[;&|`(\s]|\/)rm\s+(?:-[a-z]*[rf]|-[a-z]+\s+-[a-z]*[rf])/i,
  /(^|[;&|`(\s]|\/)(reboot|svc\s+power\s+reboot|shutdown)\b/i,
  /\bpm\s+(uninstall|clear|disable(?:-user)?|hide)\b/i,
  /\bdpm\s+(set-device-owner|remove-active-admin)\b/i,
  /\bam\s+force-stop\s+com\.studyontv\b/i,
  /(^|[;&|`(\s]|\/)(dd|mkfs|format|wipe|recovery)\b/i,
];

/** 高风险系统或破坏性命令需要行内二次确认，避免误触直接执行。 */
export function isDangerousAdbCommand(command: string): boolean {
  const clean = command.trim();
  if (!clean) return false;
  return DANGEROUS_ADB_PATTERNS.some(pattern => pattern.test(clean));
}
