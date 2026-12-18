import { API_BASE_URL } from "@/lib/api-config"
import { apiFetch, apiFetchJson, apiFetchVoid } from "@/lib/api-fetch"

/*
 * Client for the scanner integration (docs/DMS-Scanner-Integration-Guide.md). Mirrors
 * backend/dms-core's scanintake ScanDtos. Two audiences: anyone who can upload (scan to a folder) and tenant
 * administrators (gateways, watched-folder sources, scanners).
 */

const ADMIN = `${API_BASE_URL}/api/v1/admin/scanning`
const JSON_HEADERS = { "Content-Type": "application/json" }

export interface ScanCapabilities {
  resolutions?: number[]
  colorModes?: string[]
  sources?: string[]
  duplex?: boolean
  /** Can scan several pages into one document, one pass at a time (flatbed). */
  multiPage?: boolean
}

export interface ScannerDto {
  scannerId: string
  gatewayId: string
  label: string
  adapterType: "escl" | "wia" | "twain" | "sane"
  capabilities: ScanCapabilities
  enabled: boolean
  /** Enabled and its gateway has been heard from in the last two minutes. */
  online: boolean
  lastSeenAt: string | null
  /** Added by hand rather than reported by a gateway. */
  manual: boolean
  /** The host it is reached at (its IP address). */
  address: string | null
  gatewayLabel: string | null
  /** The office/site of its gateway, when one was given. */
  siteLabel: string | null
  /** Driven by the DMS server itself (direct scanning) rather than an office gateway. */
  direct: boolean
  /** The latest connection check or test scan, if any. */
  lastCheck: CheckDto | null
}

export type CheckKind = "connection" | "test_scan"

/** `connection` + `passed` = "connection verified"; `test_scan` + `passed` = "test scan succeeded". Never the same thing. */
export interface CheckDto {
  checkId: string
  scannerId: string
  kind: CheckKind
  state: "pending" | "running" | "passed" | "failed"
  errorCode: string | null
  message: string | null
  createdAt: string
  completedAt: string | null
}

export interface DirectInfoDto {
  /** The installation has approved some networks for direct scanning at all. */
  deploymentApproved: boolean
  /** This organisation may use it. */
  available: boolean
  ranges: { cidr: string; siteLabel: string | null }[]
}

/** One file the DMS can hand out. `id` is its file name; `bundlesJava` is true for every native installer. */
export interface GatewayPackageDto {
  id: string
  os: "windows" | "linux" | "macos" | "any"
  arch: string
  kind: string
  sizeBytes: number
  sha256: string
  bundlesJava: boolean
}

export interface GatewayDownloadsDto {
  version: string | null
  javaRequired: string
  available: boolean
  packages: GatewayPackageDto[]
}

export interface ScanSettings {
  resolution?: number
  colorMode?: string
  source?: string
  duplex?: boolean
  /** Scan several pages into one document: the scan waits after each page for the next one (flatbed scanners). */
  multiPage?: boolean
}

export type ScanJobStatus =
  | "queued"
  | "claimed"
  | "scanning"
  /** Multi-page: a page is in; waiting for the next page or "finish". */
  | "awaiting"
  | "uploading"
  | "completed"
  | "failed"
  | "cancelled"
  | "expired"

export interface ScanJobDto {
  jobId: string
  scannerId: string
  folderId: string
  title: string
  status: ScanJobStatus
  cancelRequested: boolean
  documentId: string | null
  errorCode: string | null
  errorMessage: string | null
  createdAt: string
  updatedAt: string
  completedAt: string | null
  /** Pages scanned so far in a multi-page job. */
  pageCount: number
}

export const TERMINAL_JOB_STATUSES: ScanJobStatus[] = [
  "completed",
  "failed",
  "cancelled",
  "expired",
]

export interface CreateScanJobRequest {
  folderId: string
  scannerId: string
  documentTypeId: string
  title: string
  settings: ScanSettings
}

export function fetchScanDevices(folderId: string): Promise<ScannerDto[]> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/folders/${folderId}/scan-devices`,
    undefined,
    "Could not load the scanners."
  )
}

export function createScanJob(body: CreateScanJobRequest): Promise<ScanJobDto> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/scan-jobs`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) },
    "Could not start the scan."
  )
}

export function fetchScanJob(jobId: string): Promise<ScanJobDto> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/scan-jobs/${jobId}`,
    undefined,
    "Could not load the scan."
  )
}

/** A multi-page scan is waiting: scan another page. */
export function scanNextPage(jobId: string): Promise<ScanJobDto> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/scan-jobs/${jobId}/next-page`,
    { method: "POST" },
    "Could not start the next page."
  )
}

/** A multi-page scan is waiting: no more pages - make the document. */
export function finishScan(jobId: string): Promise<ScanJobDto> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/scan-jobs/${jobId}/finish`,
    { method: "POST" },
    "Could not finish the scan."
  )
}

export function cancelScanJob(jobId: string): Promise<ScanJobDto> {
  return apiFetchJson(
    `${API_BASE_URL}/api/v1/scan-jobs/${jobId}/cancel`,
    { method: "POST" },
    "Could not cancel the scan."
  )
}

// --- administration ---------------------------------------------------------------------------

export interface GatewayDto {
  gatewayId: string
  label: string
  siteLabel: string | null
  enabled: boolean
  credentialPrefix: string
  lastHeartbeatAt: string | null
  online: boolean
  createdAt: string
  /** Runs inside the DMS server (direct scanning) rather than on an office PC. */
  builtin: boolean
  /** What the gateway program reported on its last contact; null for one that has not said (an older one). */
  gatewayVersion: string | null
  gatewayOs: string | null
}

/** `key` is the gateway's credential - present only in the reply to registering or rotating, never again. */
export interface GatewayRegisteredDto {
  gateway: GatewayDto
  key: string
}

export type SourceType = "scanner_panel" | "vendor_export"

export interface SourceDto {
  sourceId: string
  gatewayId: string
  label: string
  sourceType: SourceType
  destinationFolderId: string | null
  documentTypeId: string | null
  titleTemplate: string
  openToFolder: boolean
  enabled: boolean
  createdAt: string
  /** What happened to the latest file this source received. */
  lastResult: {
    state: "received" | "accepted" | "rejected"
    at: string
    message: string | null
  } | null
}

export interface SourceRequest {
  gatewayId: string
  label: string
  sourceType: SourceType
  destinationFolderId: string | null
  documentTypeId: string | null
  titleTemplate?: string
  openToFolder?: boolean
  enabled?: boolean
}

export function fetchGateways(): Promise<GatewayDto[]> {
  return apiFetchJson(
    `${ADMIN}/gateways`,
    undefined,
    "Could not load the gateways."
  )
}

export function registerGateway(body: {
  label: string
  siteLabel?: string
}): Promise<GatewayRegisteredDto> {
  return apiFetchJson(
    `${ADMIN}/gateways`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) },
    "Could not register the gateway."
  )
}

export interface PairingDto {
  /** Shown to the administrator once, e.g. "K7M4-QP2X". */
  code: string
  expiresAt: string
}

/** A one-time code (valid ten minutes) to type into the gateway app on an office PC. */
export function createPairingCode(label?: string): Promise<PairingDto> {
  return apiFetchJson(
    `${ADMIN}/pairings`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify({ label }) },
    "Could not create a pairing code."
  )
}

export interface BuiltInGatewayDto {
  gatewayId: string | null
  /** Switched on for the organisation. */
  enabled: boolean
  /** The server's gateway process is alive. */
  running: boolean
  /** It has been heard from in the last two minutes. */
  online: boolean
}

export function fetchBuiltInGateway(): Promise<BuiltInGatewayDto> {
  return apiFetchJson(
    `${ADMIN}/builtin-gateway`,
    undefined,
    "Could not load the server's scanning setting."
  )
}

/** Scan straight from the DMS server (no office PC), when the server can reach the scanners. */
export function setBuiltInGateway(
  enabled: boolean
): Promise<BuiltInGatewayDto> {
  return apiFetchJson(
    `${ADMIN}/builtin-gateway`,
    { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify({ enabled }) },
    "Could not change the server's scanning setting."
  )
}

export function setGatewayEnabled(
  id: string,
  enabled: boolean
): Promise<GatewayDto> {
  return apiFetchJson(
    `${ADMIN}/gateways/${id}/enabled`,
    { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify({ enabled }) },
    "Could not change the gateway."
  )
}

export function rotateGatewayCredential(
  id: string
): Promise<GatewayRegisteredDto> {
  return apiFetchJson(
    `${ADMIN}/gateways/${id}/rotate-credential`,
    { method: "POST" },
    "Could not issue a new credential."
  )
}

export function deleteGateway(id: string): Promise<void> {
  return apiFetchVoid(
    `${ADMIN}/gateways/${id}`,
    { method: "DELETE" },
    "Could not remove the gateway."
  )
}

export function fetchSources(): Promise<SourceDto[]> {
  return apiFetchJson(
    `${ADMIN}/sources`,
    undefined,
    "Could not load the sources."
  )
}

export function saveSource(
  id: string | null,
  body: SourceRequest
): Promise<SourceDto> {
  return apiFetchJson(
    id ? `${ADMIN}/sources/${id}` : `${ADMIN}/sources`,
    {
      method: id ? "PUT" : "POST",
      headers: JSON_HEADERS,
      body: JSON.stringify(body),
    },
    "Could not save the source."
  )
}

export function deleteSource(id: string): Promise<void> {
  return apiFetchVoid(
    `${ADMIN}/sources/${id}`,
    { method: "DELETE" },
    "Could not remove the source."
  )
}

export function fetchAllScanners(): Promise<ScannerDto[]> {
  return apiFetchJson(
    `${ADMIN}/scanners`,
    undefined,
    "Could not load the scanners."
  )
}

export function setScannerEnabled(
  id: string,
  enabled: boolean
): Promise<ScannerDto> {
  return apiFetchJson(
    `${ADMIN}/scanners/${id}/enabled`,
    { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify({ enabled }) },
    "Could not change the scanner."
  )
}

/** What is sent to add or change a scanner. The gateway may be left out when the organisation has only one. */
export interface ScannerInput {
  label: string
  ipAddress: string
  adapterType?: ScannerDto["adapterType"]
  gatewayId?: string
}

export function addScanner(input: ScannerInput): Promise<ScannerDto> {
  return apiFetchJson(
    `${ADMIN}/scanners`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(input) },
    "Could not add the scanner."
  )
}

export function updateScanner(
  id: string,
  input: ScannerInput
): Promise<ScannerDto> {
  return apiFetchJson(
    `${ADMIN}/scanners/${id}`,
    { method: "PUT", headers: JSON_HEADERS, body: JSON.stringify(input) },
    "Could not update the scanner."
  )
}

export function deleteScanner(id: string): Promise<void> {
  return apiFetchVoid(
    `${ADMIN}/scanners/${id}`,
    { method: "DELETE" },
    "Could not remove the scanner."
  )
}

/** The gateways to choose from when adding a scanner - for anyone who may manage scanners. */
export function fetchScannerGateways(): Promise<GatewayDto[]> {
  return apiFetchJson(
    `${ADMIN}/scanner-gateways`,
    undefined,
    "Could not load the gateways."
  )
}

export function requestScannerCheck(
  id: string,
  kind: CheckKind
): Promise<CheckDto> {
  return apiFetchJson(
    `${ADMIN}/scanners/${id}/checks`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify({ kind }) },
    "Could not start the check."
  )
}

export async function fetchLatestCheck(id: string): Promise<CheckDto | null> {
  const r = await apiFetch(
    `${ADMIN}/scanners/${id}/checks/latest`,
    undefined,
    "Could not load the check."
  )
  return r.status === 204 ? null : ((await r.json()) as CheckDto)
}

export function fetchDirectInfo(): Promise<DirectInfoDto> {
  return apiFetchJson(
    `${ADMIN}/direct`,
    undefined,
    "Could not load the direct scanning setting."
  )
}

export function fetchGatewayDownloads(): Promise<GatewayDownloadsDto> {
  return apiFetchJson(
    `${ADMIN}/gateway-downloads`,
    undefined,
    "Could not load the gateway downloads."
  )
}

/** Fetches the package through the signed-in session (no link anyone else could open) and saves it. */
export async function downloadGatewayFile(id: string): Promise<void> {
  const response = await apiFetch(
    `${ADMIN}/gateway-downloads/${encodeURIComponent(id)}`,
    undefined,
    "Could not download the gateway."
  )
  const url = URL.createObjectURL(await response.blob())
  const a = document.createElement("a")
  a.href = url
  a.download = id
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

// --- scan inbox -----------------------------------------------------------------------------------

const INBOX = `${API_BASE_URL}/api/v1/scan-inbox`

export interface InboxItemDto {
  itemId: string
  sourceLabel: string
  originalFilename: string
  suggestedTitle: string
  sizeBytes: number
  receivedAt: string
  /** Someone is filing it right now. */
  filing: boolean
}

export interface InboxPage {
  content: InboxItemDto[]
  totalElements: number
}

export interface InboxFiled {
  status: "filed" | "rejected"
  documentId: string | null
  message: string | null
}

export function fetchInbox(): Promise<InboxPage> {
  return apiFetchJson(
    `${INBOX}?size=100`,
    undefined,
    "Could not load the scan inbox."
  )
}

export function fileInboxItem(
  id: string,
  body: { folderId: string; documentTypeId: string; title: string }
): Promise<InboxFiled> {
  return apiFetchJson(
    `${INBOX}/${id}/file`,
    { method: "POST", headers: JSON_HEADERS, body: JSON.stringify(body) },
    "Could not file the scan."
  )
}

export function discardInboxItem(id: string): Promise<void> {
  return apiFetchVoid(
    `${INBOX}/${id}`,
    { method: "DELETE" },
    "Could not discard the scan."
  )
}

export async function downloadInboxItem(
  item: InboxItemDto
): Promise<{ blob: Blob; filename: string }> {
  const { apiFetch } = await import("@/lib/api-fetch")
  const response = await apiFetch(
    `${INBOX}/${item.itemId}/content`,
    undefined,
    "Could not download the scan."
  )
  return { blob: await response.blob(), filename: item.originalFilename }
}
