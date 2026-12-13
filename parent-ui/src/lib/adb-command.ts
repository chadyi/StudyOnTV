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
