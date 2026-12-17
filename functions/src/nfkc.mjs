import { createHash } from 'node:crypto'
import tables from './unicode16-nfkc.json' with {type:'json'}
import unicode from './unicode16-fold.json' with {type:'json'}

// Bind both stages of LookupNames v1 to the same ICU4J release, independently
// of managed Node updates. Never fall back to host data on an artifact mismatch.
const fingerprint = createHash('sha256').update(JSON.stringify([tables, unicode.fold])).digest('hex')
if (unicode.icu !== '76.1' || unicode.unicode !== '16.0' ||
    fingerprint !== 'a7347bb48539c1090ed58e0a489eb965f2f379593af2660edbdc1ec07060abfd') {
  throw new Error('unsupported-normalization-runtime')
}

const { decompose, ccc, compose } = tables
const combiningClass = cp => ccc[cp] ?? 0

/** Unicode 16 NFKC for bounded, well-formed lookup names. */
export function nfkc(value) {
  const ordered = []
  let marks = []
  for (const char of value) {
    const cp = char.codePointAt(0)
    for (const part of decompose[cp] ?? [cp]) {
      if (combiningClass(part)) {
        marks.push(part)
      } else {
        // Stable sort preserves equal classes and never crosses a starter.
        ordered.push(...marks.sort((a,b) => combiningClass(a) - combiningClass(b)), part)
        marks = []
      }
    }
  }
  ordered.push(...marks.sort((a,b) => combiningClass(a) - combiningClass(b)))

  const result = []
  let starter = -1, previous = 0
  for (const cp of ordered) {
    const current = combiningClass(cp)
    // An intervening mark of equal or higher class blocks composition.
    if (starter >= 0 && (previous === 0 || previous < current)) {
      const combined = compose[`${result[starter]},${cp}`]
      if (combined !== undefined) {
        result[starter] = combined
        continue
      }
    }
    if (current === 0) starter = result.length
    result.push(cp)
    previous = current
  }
  return result.map(cp => String.fromCodePoint(cp)).join('')
}
