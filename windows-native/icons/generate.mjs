import assert from 'node:assert/strict'
import { readFileSync, writeFileSync } from 'node:fs'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MorphIcon } from 'morphicons/react'
import { SPRING_PRESETS } from 'morphicons'
import { pairs } from './pairs.mjs'

const target = new URL('../src/TrackFerry.Desktop/Controls/IconPaths.g.cs', import.meta.url)
const probes = 32

function contours(from, to, progress) {
  const html = renderToStaticMarkup(createElement(MorphIcon, { from, to, progress }))
  const path = html.match(/<path d="([^"]+)"/)[1]
  assert.match(path, /^[MLZ0-9 .-]+$/)
  return path.slice(1).split('M').map(part => ({
    closed: part.endsWith('Z'),
    points: part.replace(/Z$/, '').split('L').map(point => point.split(' ').map(Number)),
  }))
}

function vertices(samples) {
  const keep = [0]
  function split(start, end) {
    let error = 0.07
    let corner
    for (const points of samples) {
      const [left, top] = points[start]
      const [right, bottom] = points[end]
      for (let index = start + 1; index < end; index++) {
        const ratio = (index - start) / (end - start)
        const distance = Math.hypot(points[index][0] - left - ratio * (right - left),
          points[index][1] - top - ratio * (bottom - top))
        if (distance > error) {
          error = distance
          corner = index
        }
      }
    }
    if (corner !== undefined) {
      split(start, corner)
      split(corner, end)
    } else keep.push(end)
  }
  split(0, samples[0].length - 1)
  return keep
}

function generate(name, [from, to, paint = 'stroke']) {
  const timeline = Array.from({ length: probes + 1 }, (_, index) =>
    contours(from, to, Math.min(0.999999, Math.max(0.000001, index / probes))))
  assert.notDeepEqual(timeline[0], timeline.at(-1), name)
  const paths = timeline[0].map(({ closed, points }, contour) => {
    const samples = timeline.map(frame => {
      assert.equal(frame.length, timeline[0].length, name)
      assert.equal(frame[contour].closed, closed, name)
      assert.equal(frame[contour].points.length, points.length, name)
      return frame[contour].points
    })
    const keep = vertices(samples)
    const step = [32, 16, 8, 4, 2].find(stride => samples.every((sample, index) => {
      const start = Math.min(probes - stride, index - index % stride)
      const ratio = (index - start) / stride
      return sample.every((point, vertex) => {
        const error = point.map((value, axis) => value - samples[start][vertex][axis] * (1 - ratio)
          - samples[start + stride][vertex][axis] * ratio)
        return Math.hypot(...error) < 0.14
      })
    }))
    assert.ok(step, `${name} deviates from MorphIcon`)
    const keys = samples.filter((_, index) => index % step === 0)
    const rows = keys.map(key => `            [${keep.flatMap(index => key[index]).join(',')}],`)
    return `        new(${closed}, [\n${rows.join('\n')}\n        ]),`
  })
  return `    private static readonly IconPaths ${name} = new(${paint !== 'stroke'}, ${paint === 'ring'}, [\n${paths.join('\n')}\n    ]);`
}

const { k: stiffness, c: damping } = SPRING_PRESETS.snappy
const output = `namespace TrackFerry.Desktop.Controls;

public enum IconKind
{
${Object.keys(pairs).map(name => `    ${name},`).join('\n')}
}

internal sealed record IconContour(bool Closed, double[][] Keys);

internal sealed record IconPaths(bool Filled, bool EvenOdd, IconContour[] Contours)
{
    public const double Stiffness = ${stiffness};
    public const double Damping = ${damping};

    public static IconPaths For(IconKind kind) => kind switch
    {
${Object.keys(pairs).map(name => `        IconKind.${name} => ${name},`).join('\n')}
        _ => throw new System.ArgumentOutOfRangeException(nameof(kind))
    };

${Object.entries(pairs).map(([name, pair]) => generate(name, pair)).join('\n\n')}
}
`
if (process.argv.includes('--check')) {
  assert.ok(readFileSync(target, 'utf8').replaceAll('\r\n', '\n') === output, '请运行 npm run generate 更新图标')
} else writeFileSync(target, output)
console.log(`${Object.keys(pairs).length} 组图标，每组核对 ${probes + 1} 帧`)
