/**
 * Files shared to the app from the phone's share sheet, kept in IndexedDB between the service
 * worker (which receives the POST) and the upload page (which sends them to /api/v1/documents).
 * Shared by the service worker and the page, so it uses only the IndexedDB API.
 */

const DB_NAME = 'share-target'
const STORE = 'shares'

export interface SharedBatch {
  files: File[]
  text?: string
  receivedAt: number
}

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1)
    request.onupgradeneeded = () => request.result.createObjectStore(STORE)
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error ?? new Error('IndexedDB open failed'))
  })
}

async function withStore<T>(mode: IDBTransactionMode, work: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open()
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction(STORE, mode)
      const request = work(tx.objectStore(STORE))
      tx.oncomplete = () => resolve(request.result)
      tx.onerror = () => reject(tx.error ?? new Error('IndexedDB transaction failed'))
      tx.onabort = () => reject(tx.error ?? new Error('IndexedDB transaction aborted'))
    })
  } finally {
    db.close()
  }
}

export function saveShare(id: string, batch: SharedBatch): Promise<IDBValidKey> {
  return withStore('readwrite', (s) => s.put(batch, id))
}

export function loadShare(id: string): Promise<SharedBatch | undefined> {
  return withStore('readonly', (s) => s.get(id) as IDBRequest<SharedBatch | undefined>)
}

export function deleteShare(id: string): Promise<undefined> {
  return withStore('readwrite', (s) => s.delete(id))
}
