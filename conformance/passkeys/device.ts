/** A device with one passkey: what the browser returns for it, right or changed before it is signed. */
import { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, type KeyObject, randomBytes, sign } from 'node:crypto'

export const SITE = { rpId: 'shop.example', rpName: 'Shop', origins: ['https://shop.example', 'android:apk-key-hash:7d1043'] }

export const b64 = (data: Uint8Array | string): string => Buffer.from(data).toString('base64url')
export const unb64 = (text: string): Buffer => Buffer.from(text, 'base64url')
const sha256 = (data: Uint8Array | string): Buffer => createHash('sha256').update(data).digest()

/** Bits of the flags: present, verified, can be synced, is synced, credential, extensions. */
export const UP = 1
export const UV = 4
export const BE = 8
export const BS = 16
export const AT = 64
export const ED = 128

function head(major: number, value: number): Buffer {
  if (value < 24) return Buffer.from([(major << 5) | value])
  if (value < 0x100) return Buffer.from([(major << 5) | 24, value])
  return Buffer.from([(major << 5) | 25, value >> 8, value & 0xff])
}

export function cbor(value: any): Buffer {
  if (value === null) return Buffer.from([0xf6])
  if (typeof value === 'boolean') return Buffer.from([value ? 0xf5 : 0xf4])
  if (typeof value === 'number') return value < 0 ? head(1, -1 - value) : head(0, value)
  if (typeof value === 'string') return Buffer.concat([head(3, Buffer.from(value).length), Buffer.from(value)])
  if (value instanceof Uint8Array) return Buffer.concat([head(2, value.length), value])
  if (Array.isArray(value)) return Buffer.concat([head(4, value.length), ...value.map(cbor)])
  return Buffer.concat([head(5, value.size), ...[...value].flatMap(([k, v]: any) => [cbor(k), cbor(v)])])
}

export interface TTweaks {
  origin?: string
  rpId?: string
  flags?: number
  signCount?: number
  client?: Record<string, unknown>
  key?: (key: Map<number, any>) => void
  /** Bytes at the end of what the device says. */
  extra?: Uint8Array
  /** The attestation object. */
  object?: (map: Map<string, any>) => void
  userHandle?: string | null
}

export class Device {
  readonly alg: -7 | -8 | -257
  readonly credentialId: Buffer
  readonly publicKey: KeyObject
  signCount = 0
  flags = UP | UV | BE | BS
  userHandle?: string
  readonly #privateKey: KeyObject

  constructor(alg: -7 | -8 | -257 = -7, credentialId: Buffer = randomBytes(32), privateKey?: string) {
    this.alg = alg
    this.credentialId = credentialId
    if (privateKey) {
      this.#privateKey = createPrivateKey({ key: unb64(privateKey), format: 'der', type: 'pkcs8' })
      this.publicKey = createPublicKey(this.#privateKey)
      return
    }
    const pair =
      alg === -7
        ? generateKeyPairSync('ec', { namedCurve: 'P-256' })
        : alg === -8
          ? generateKeyPairSync('ed25519')
          : generateKeyPairSync('rsa', { modulusLength: 2048 })
    this.#privateKey = pair.privateKey
    this.publicKey = pair.publicKey
  }

  /** For another program that plays this device. */
  get privateKey(): string {
    return b64(this.#privateKey.export({ format: 'der', type: 'pkcs8' }))
  }

  /** As the user table has it. */
  stored(createdAt: number, name: string) {
    return { id: this.id, publicKey: b64(this.publicKey.export({ format: 'der', type: 'spki' })), alg: this.alg, signCount: 0, backedUp: true, transports: ['internal'], name, createdAt }
  }

  get id(): string {
    return b64(this.credentialId)
  }

  #cose(): Map<number, any> {
    const jwk = this.publicKey.export({ format: 'jwk' }) as Record<string, string>
    if (this.alg === -7) return new Map<number, any>([[1, 2], [3, -7], [-1, 1], [-2, unb64(jwk.x!)], [-3, unb64(jwk.y!)]])
    if (this.alg === -8) return new Map<number, any>([[1, 1], [3, -8], [-1, 6], [-2, unb64(jwk.x!)]])
    return new Map<number, any>([[1, 3], [3, -257], [-1, unb64(jwk.n!)], [-2, unb64(jwk.e!)]])
  }

  #data(tweaks: TTweaks, flags: number, tail: Uint8Array): Buffer {
    const counter = Buffer.alloc(4)
    counter.writeUInt32BE(tweaks.signCount ?? this.signCount)
    return Buffer.concat([sha256(tweaks.rpId ?? SITE.rpId), Buffer.from([tweaks.flags ?? flags]), counter, tail, tweaks.extra ?? Buffer.alloc(0)])
  }

  #client(type: string, challenge: string, tweaks: TTweaks): Buffer {
    return Buffer.from(JSON.stringify({ type, challenge, origin: tweaks.origin ?? SITE.origins[0], crossOrigin: false, ...tweaks.client }))
  }

  #answer(response: Record<string, unknown>): any {
    return { id: this.id, rawId: this.id, type: 'public-key', clientExtensionResults: {}, response }
  }

  /** `navigator.credentials.create()` */
  create(challenge: string, userId: string, tweaks: TTweaks = {}): any {
    this.userHandle = b64(userId)
    const key = this.#cose()
    tweaks.key?.(key)
    const length = Buffer.alloc(2)
    length.writeUInt16BE(this.credentialId.length)
    const authData = this.#data(tweaks, this.flags | AT, Buffer.concat([Buffer.alloc(16), length, this.credentialId, cbor(key)]))
    const object = new Map<string, any>([['fmt', 'none'], ['attStmt', new Map()], ['authData', authData]])
    tweaks.object?.(object)
    return this.#answer({
      clientDataJSON: b64(this.#client('webauthn.create', challenge, tweaks)),
      attestationObject: b64(cbor(object)),
      transports: ['internal', 'hybrid'],
    })
  }

  /** `navigator.credentials.get()` */
  get(challenge: string, tweaks: TTweaks = {}): any {
    const data = this.#data(tweaks, this.flags, Buffer.alloc(0))
    const client = this.#client('webauthn.get', challenge, tweaks)
    const userHandle = tweaks.userHandle === undefined ? this.userHandle : tweaks.userHandle
    return this.#answer({
      clientDataJSON: b64(client),
      authenticatorData: b64(data),
      signature: b64(sign(this.alg === -8 ? null : 'sha256', Buffer.concat([data, sha256(client)]), this.#privateKey)),
      ...(userHandle != null && { userHandle }),
    })
  }
}
