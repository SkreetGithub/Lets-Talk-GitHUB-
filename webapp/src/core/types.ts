// Let Talk data shapes, mirroring the Supabase tables the iPhone app uses.
// Column names stay snake_case in rows; the core maps them to these camelCase models.

export type MessageType = "text" | "image" | "video" | "audio" | "file" | "location" | "contact" | "system";
export type MessageStatus = "sending" | "sent" | "delivered" | "read" | "failed";

export interface Profile {
  id: string;
  email: string;
  name: string;
  phone: string;
  photoUrl: string | null;
  gender: "male" | "female" | null;
  voiceId: string | null;
  language: string | null;
  /** Billing plan from profiles.plan (column not live yet → "free"). */
  plan: import("./plans").PlanId;
  isOnline: boolean;
  lastSeen: string | null;
}

export interface Attachment {
  id: string;
  /** "lettalk-media://<bucket>/<path>" for private media, or an https URL. */
  url: string;
  type: "image" | "video" | "audio" | "document";
  size: number;
  name: string;
}

export interface Message {
  id: string;
  chatId: string;
  senderId: string;
  receiverId: string;
  content: string;
  timestamp: string;
  type: MessageType;
  status: MessageStatus;
  attachments: Attachment[];
  metadata: Record<string, string>;
  readAt: string | null;
}

export interface Chat {
  id: string;
  participants: string[];
  lastUpdated: string;
  isPinned: boolean;
  /** Messages to me in this chat that I haven't read. */
  unread: number;
  lastMessage: { content: string; senderId: string; timestamp: string; type: MessageType; isRead: boolean } | null;
}

export interface Contact {
  id: string;
  name: string;
  phone: string;
  email: string;
  /** The Let Talk account this contact belongs to, when known. */
  userId: string | null;
}

export type CallStatus = "initiated" | "ringing" | "answered" | "ended" | "rejected" | "missed";

export interface CallRow {
  id: string;
  callerId: string;
  calleeId: string;
  isVideo: boolean;
  status: CallStatus;
  createdAt: string;
  participants: string[];
  answeredAt: string | null;
  endedAt: string | null;
}

export interface CallRecord {
  id: string;
  otherUserId: string;
  isVideo: boolean;
  outgoing: boolean;
  missed: boolean;
  timestamp: string;
  durationSeconds: number;
}

export type SignalType = "offer" | "answer" | "iceCandidate" | "callEnd";

export interface SignalRow {
  id: string;
  callId: string;
  type: SignalType;
  senderId: string;
  sdp: string | null;
  candidate: string | null;
  sdpMLineIndex: number | null;
  sdpMid: string | null;
  timestamp: string;
}

export type Unsubscribe = () => void;
