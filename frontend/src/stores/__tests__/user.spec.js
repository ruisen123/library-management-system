// @vitest-environment jsdom
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'

vi.mock('@/api/auth', () => ({ login: vi.fn(), register: vi.fn(), logout: vi.fn() }))
vi.mock('@/api/fine', () => ({ listFines: vi.fn() }))
vi.mock('@/api/reservation', () => ({ listMyReservations: vi.fn() }))

import { useUserStore } from '@/stores/user'
import { login as loginApi, register as registerApi, logout as logoutApi } from '@/api/auth'
import { listFines } from '@/api/fine'
import { listMyReservations } from '@/api/reservation'

const READER = { id: 3, username: 'reader001', role: 'READER', realName: '张三' }

describe('useUserStore 用户会话状态', () => {
  beforeEach(() => {
    localStorage.clear()
    vi.resetAllMocks()
    setActivePinia(createPinia())
  })

  it('初始状态从 localStorage 恢复 token 与用户信息', () => {
    localStorage.setItem('token', 'stored-token')
    localStorage.setItem('user', JSON.stringify(READER))
    const store = useUserStore()
    expect(store.token).toBe('stored-token')
    expect(store.isLoggedIn).toBe(true)
    expect(store.role).toBe('READER')
    expect(store.roleLabel).toBe('读者')
    expect(store.userInfo.realName).toBe('张三')
  })

  it('localStorage 中 user 损坏时兜底为空对象并清理该键（不白屏）', () => {
    localStorage.setItem('token', 't')
    localStorage.setItem('user', '{bad json')
    const store = useUserStore()
    expect(store.userInfo).toEqual({})
    expect(localStorage.getItem('user')).toBe(null)
    expect(store.roleLabel).toBe('')
  })

  it('login 成功：写入 token/user 并持久化，token 请求头来源同步', async () => {
    loginApi.mockResolvedValue({ data: { token: 't-login', user: READER } })
    const store = useUserStore()
    const user = await store.login({ username: 'reader001', password: '123456' })
    expect(loginApi).toHaveBeenCalledWith({ username: 'reader001', password: '123456' })
    expect(user).toEqual(READER)
    expect(store.token).toBe('t-login')
    expect(store.isLoggedIn).toBe(true)
    expect(store.roleLabel).toBe('读者')
    expect(localStorage.getItem('token')).toBe('t-login')
    expect(JSON.parse(localStorage.getItem('user')).username).toBe('reader001')
  })

  it('register 成功同样落库（注册即登录）', async () => {
    registerApi.mockResolvedValue({ data: { token: 't-register', user: READER } })
    const store = useUserStore()
    await store.register({ username: 'reader001', password: 'abc12345' })
    expect(store.token).toBe('t-register')
    expect(localStorage.getItem('token')).toBe('t-register')
  })

  it('logout 立即清空本地状态，并用原令牌异步请求服务端吊销', async () => {
    loginApi.mockResolvedValue({ data: { token: 't1', user: READER } })
    logoutApi.mockResolvedValue({ code: 200 })
    const store = useUserStore()
    await store.login({ username: 'reader001', password: '123456' })
    store.unpaidFineCount = 2
    store.reservationReadyCount = 1

    store.logout()

    expect(logoutApi).toHaveBeenCalledWith('t1')
    expect(store.token).toBe('')
    expect(store.userInfo).toEqual({})
    expect(store.isLoggedIn).toBe(false)
    expect(store.unpaidFineCount).toBe(0)
    expect(store.reservationReadyCount).toBe(0)
    expect(localStorage.getItem('token')).toBe(null)
    expect(localStorage.getItem('user')).toBe(null)
  })

  it('logout 服务端吊销失败时仍完成本地清态；未登录时不请求服务端', async () => {
    loginApi.mockResolvedValue({ data: { token: 't2', user: READER } })
    logoutApi.mockRejectedValue(new Error('network down'))
    const store = useUserStore()
    await store.login({ username: 'reader001', password: '123456' })

    expect(() => store.logout()).not.toThrow()
    expect(store.token).toBe('')
    expect(localStorage.getItem('token')).toBe(null)

    logoutApi.mockClear()
    store.logout()
    expect(logoutApi).not.toHaveBeenCalled()
  })

  it('clearSession 只清本地不发请求（供 401 拦截回调使用，避免循环）', async () => {
    loginApi.mockResolvedValue({ data: { token: 't3', user: READER } })
    const store = useUserStore()
    await store.login({ username: 'reader001', password: '123456' })
    logoutApi.mockClear()

    store.clearSession()

    expect(logoutApi).not.toHaveBeenCalled()
    expect(store.token).toBe('')
    expect(localStorage.getItem('token')).toBe(null)
  })

  it('updateInfo 合并更新并持久化到 localStorage', () => {
    localStorage.setItem('token', 't1')
    localStorage.setItem('user', JSON.stringify(READER))
    const store = useUserStore()
    store.updateInfo({ realName: '张三丰', phone: '13900000000' })
    expect(store.userInfo.realName).toBe('张三丰')
    expect(store.userInfo.username).toBe('reader001')
    expect(JSON.parse(localStorage.getItem('user')).realName).toBe('张三丰')
  })

  it('refreshUnpaidFines：仅已登录读者发请求并写入未缴笔数', async () => {
    localStorage.setItem('token', 't1')
    localStorage.setItem('user', JSON.stringify(READER))
    listFines.mockResolvedValue({ data: { total: 3 } })
    const store = useUserStore()
    await store.refreshUnpaidFines()
    expect(listFines).toHaveBeenCalledWith({ page: 1, size: 1, status: 1 })
    expect(store.unpaidFineCount).toBe(3)
  })

  it('refreshUnpaidFines：非读者 / 未登录不发请求且计数归零；请求失败静默归零', async () => {
    const admin = { id: 1, username: 'admin', role: 'ADMIN' }
    localStorage.setItem('token', 't1')
    localStorage.setItem('user', JSON.stringify(admin))
    let store = useUserStore()
    store.unpaidFineCount = 5
    await store.refreshUnpaidFines()
    expect(listFines).not.toHaveBeenCalled()
    expect(store.unpaidFineCount).toBe(0)

    localStorage.clear()
    setActivePinia(createPinia())
    store = useUserStore()
    listFines.mockResolvedValue({ data: { total: 9 } })
    await store.refreshUnpaidFines()
    expect(listFines).not.toHaveBeenCalled()
    expect(store.unpaidFineCount).toBe(0)

    localStorage.setItem('token', 't1')
    localStorage.setItem('user', JSON.stringify(READER))
    setActivePinia(createPinia())
    store = useUserStore()
    listFines.mockRejectedValue(new Error('network down'))
    await store.refreshUnpaidFines()
    expect(store.unpaidFineCount).toBe(0)
  })

  it('refreshReservationReady：读者请求待取书数量；失败静默归零', async () => {
    localStorage.setItem('token', 't1')
    localStorage.setItem('user', JSON.stringify(READER))
    listMyReservations.mockResolvedValue({ data: { total: 2 } })
    const store = useUserStore()
    await store.refreshReservationReady()
    expect(listMyReservations).toHaveBeenCalledWith({ page: 1, size: 1, status: 2 })
    expect(store.reservationReadyCount).toBe(2)

    listMyReservations.mockRejectedValue(new Error('network down'))
    await store.refreshReservationReady()
    expect(store.reservationReadyCount).toBe(0)
  })
})
