// @vitest-environment jsdom
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { saveBlobResponse } from '@/utils/download'

function excelBlob() {
  return new Blob(['excel-bytes'], { type: 'application/octet-stream' })
}

function captureDownload() {
  const captured = {}
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function () {
    captured.href = this.getAttribute('href')
    captured.download = this.download
  })
  return captured
}

describe('saveBlobResponse 保存后端 Blob 下载', () => {
  beforeEach(() => {
    URL.createObjectURL = vi.fn(() => 'blob:mock-url')
    URL.revokeObjectURL = vi.fn()
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it('空响应、非 Blob、零字节文件一律拒绝（不触发下载）', () => {
    expect(() => saveBlobResponse(null, 'a.xlsx')).toThrow('下载失败：服务器返回空文件')
    expect(() => saveBlobResponse({ data: null }, 'a.xlsx')).toThrow('下载失败：服务器返回空文件')
    expect(() => saveBlobResponse({ data: new Blob([]) }, 'a.xlsx')).toThrow(
      '下载失败：服务器返回空文件'
    )
  })

  it('Blob 实际是 JSON / HTML（业务失败）时拒绝保存为 Excel', () => {
    const json = new Blob(['{"code":400,"msg":"x"}'], { type: 'application/json' })
    const html = new Blob(['<html>413</html>'], { type: 'text/html' })
    expect(() => saveBlobResponse({ data: json }, 'a.xlsx')).toThrow('不是 Excel 文件')
    expect(() => saveBlobResponse({ data: html }, 'a.xlsx')).toThrow('不是 Excel 文件')
  })

  it('优先使用 Content-Disposition 的 filename*（RFC 5987 中文文件名解码）', () => {
    const captured = captureDownload()
    const headers = {
      'content-disposition':
        'attachment; filename="fallback.xlsx"; filename*=UTF-8\'\'%E5%9B%BE%E4%B9%A6%E6%8A%A5%E8%A1%A8.xlsx'
    }
    saveBlobResponse({ data: excelBlob(), headers }, 'fallback.xlsx')
    expect(captured.download).toBe('图书报表.xlsx')
    expect(captured.href).toBe('blob:mock-url')
    expect(document.querySelectorAll('a').length).toBe(0)
  })

  it('filename* 解码失败时回退到普通 filename；没有 filename 时用兜底名', () => {
    const captured = captureDownload()
    saveBlobResponse(
      {
        data: excelBlob(),
        headers: {
          'Content-Disposition': 'attachment; filename="plain.xlsx"; filename*=UTF-8\'\'%E0%A4%A'
        }
      },
      'fallback.xlsx'
    )
    expect(captured.download).toBe('plain.xlsx')

    saveBlobResponse({ data: excelBlob(), headers: {} }, '默认报表.xlsx')
    expect(captured.download).toBe('默认报表.xlsx')
  })

  it('下载触发后延迟 1 秒释放 ObjectURL（避免下载尚未开始就被回收）', () => {
    vi.useFakeTimers()
    captureDownload()
    saveBlobResponse({ data: excelBlob(), headers: {} }, 'a.xlsx')
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1000)
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:mock-url')
  })
})
