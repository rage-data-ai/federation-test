import { describe, expect, it } from 'vitest'
import { edgeWhenLabel, edgeWhenOptionsFor, nextEdgeWhen } from './nodeCatalog'

describe('edge when labels', () => {
  it('maps runtime when to short labels', () => {
    expect(edgeWhenLabel('true')).toBe('满足')
    expect(edgeWhenLabel('false')).toBe('不满足')
    expect(edgeWhenLabel('是')).toBe('满足')
    expect(edgeWhenLabel('否')).toBe('不满足')
    expect(edgeWhenLabel('满足条件')).toBe('满足')
    expect(edgeWhenLabel('不满足条件')).toBe('不满足')
    expect(edgeWhenLabel('continue')).toBe('')
    expect(edgeWhenLabel('default')).toBe('')
    expect(edgeWhenLabel('clarify')).toBe('澄清')
    expect(edgeWhenLabel('error')).toBe('出错')
  })

  it('picks next unused when for if_else', () => {
    expect(nextEdgeWhen('if_else', [])).toBe('满足条件')
    expect(nextEdgeWhen('if_else', ['满足条件'])).toBe('不满足条件')
    expect(nextEdgeWhen('if_else', ['满足条件', '不满足条件'])).toBe('default')
    expect(nextEdgeWhen('if_else', ['true'])).toBe('不满足条件')
  })

  it('filters options by source', () => {
    expect(edgeWhenOptionsFor('if_else').map((item) => item.value)).toEqual([
      'default',
      '满足条件',
      '不满足条件'
    ])
    expect(edgeWhenOptionsFor('ontology').map((item) => item.value)).toEqual([
      'default',
      'clarify'
    ])
    expect(edgeWhenOptionsFor('metadata').map((item) => item.value)).toEqual([
      'default',
      'error'
    ])
    expect(edgeWhenOptionsFor('knowledge').map((item) => item.value)).toEqual(['default'])
  })
})
