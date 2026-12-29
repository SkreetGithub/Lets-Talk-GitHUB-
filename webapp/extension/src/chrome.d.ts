// Only the parts of Chrome's extension interface that we use (so no extra package is needed).
interface ChromeEvent<F> { addListener(f: F): void }
interface ChromePort { name: string; postMessage(m: unknown): void; onMessage: ChromeEvent<(m: unknown) => void>; onDisconnect: ChromeEvent<() => void> }
declare const chrome: {
  runtime: {
    getURL(path: string): string;
    connect(o: { name: string }): ChromePort;
    onConnect: ChromeEvent<(p: ChromePort) => void>;
    getContexts(f: { contextTypes?: string[] }): Promise<{ contextType: string; windowId: number }[]>;
  };
  storage: { local: { get(k: string): Promise<Record<string, unknown>>; set(o: Record<string, unknown>): Promise<void>; remove(k: string): Promise<void> } };
  tabs: {
    create(o: { url: string }): Promise<{ id?: number }>;
    getCurrent(): Promise<{ id?: number } | undefined>;
    remove(id: number): Promise<void>;
  };
  action: { setBadgeText(o: { text: string }): Promise<void>; setBadgeBackgroundColor(o: { color: string }): Promise<void>; setBadgeTextColor(o: { color: string }): Promise<void> };
  sidePanel: { setPanelBehavior(o: { openPanelOnActionClick: boolean }): Promise<void> };
};
