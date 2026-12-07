<template>
  <!-- 登录页：左品牌区（知识蓝渐变）+ 右表单区（居中 400px）。不放照片、不插画 -->
  <div class="login-page">
    <!-- ===== 左：品牌区 45% ===== -->
    <aside class="brand-side">
      <div class="brand-inner">
        <div class="brand-name">LibMS</div>
        <div class="brand-sub">图书借阅管理系统</div>
        <p class="brand-desc">面向中小型图书馆的借还管理平台</p>
        <div class="brand-feats">借还 · 预约 · 巡检</div>
      </div>
    </aside>

    <!-- ===== 右：表单区 55% ===== -->
    <main class="form-side">
      <div class="form-wrap">
        <h1 class="login-title">{{ mode === 'login' ? '欢迎登录' : '注册读者证' }}</h1>
        <p class="login-sub">
          {{
            mode === 'login'
              ? '请使用系统分配的账号进入'
              : '填写信息后即可自助借阅，注册成功自动登录'
          }}
        </p>

        <!-- ========== 登录 ========== -->
        <template v-if="mode === 'login'">
          <el-form
            ref="formRef"
            class="login-form"
            :model="form"
            :rules="rules"
            label-position="top"
            @keyup.enter="handleLogin"
          >
            <el-form-item prop="username">
              <el-input
                v-model="form.username"
                placeholder="请输入登录名"
                size="large"
                data-testid="login-username"
              >
                <template #prefix
                  ><el-icon><User /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-form-item prop="password">
              <el-input
                v-model="form.password"
                type="password"
                placeholder="请输入密码"
                size="large"
                show-password
                data-testid="login-password"
              >
                <template #prefix
                  ><el-icon><Lock /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-button
              class="btn-primary-full"
              type="primary"
              size="large"
              :loading="loading"
              data-testid="login-submit"
              @click="handleLogin"
            >
              登 录
            </el-button>
          </el-form>

          <div class="mode-switch">
            <span>还没有读者证？</span>
            <el-button
              link
              type="primary"
              data-testid="register-toggle"
              @click="switchMode('register')"
            >
              立即注册
            </el-button>
          </div>

          <!-- 演示账号：视觉降级为小按钮，点击直接登录（沿用 quickLogin，不需再点主按钮） -->
          <div v-if="showQuickLogin" class="demo-area">
            <div class="demo-label">演示账号（密码 123456）</div>
            <div class="demo-btns">
              <el-button
                class="demo-btn"
                data-testid="quick-login-admin"
                @click="quickLogin('admin')"
              >
                系统管理员
              </el-button>
              <el-button
                class="demo-btn"
                data-testid="quick-login-librarian"
                @click="quickLogin('librarian01')"
              >
                图书管理员
              </el-button>
              <el-button
                class="demo-btn"
                data-testid="quick-login-reader"
                @click="quickLogin('reader001')"
              >
                读者
              </el-button>
            </div>
          </div>
        </template>

        <!-- ========== 注册 ========== -->
        <template v-else>
          <el-form
            ref="registerRef"
            class="login-form"
            :model="registerForm"
            :rules="registerRules"
            label-position="top"
            @keyup.enter="handleRegister"
          >
            <el-form-item prop="username">
              <el-input
                v-model="registerForm.username"
                placeholder="登录名（字母开头，3-30 位）"
                size="large"
                data-testid="register-username"
              >
                <template #prefix
                  ><el-icon><User /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-form-item prop="realName">
              <el-input
                v-model="registerForm.realName"
                placeholder="真实姓名"
                size="large"
                data-testid="register-realname"
              >
                <template #prefix
                  ><el-icon><Avatar /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-form-item prop="phone">
              <el-input
                v-model="registerForm.phone"
                placeholder="手机号"
                size="large"
                maxlength="11"
                data-testid="register-phone"
              >
                <template #prefix
                  ><el-icon><Iphone /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-form-item prop="gender">
              <el-select v-model="registerForm.gender" class="select-full" size="large">
                <el-option label="性别（选填）：未知" :value="0" />
                <el-option label="男" :value="1" />
                <el-option label="女" :value="2" />
              </el-select>
            </el-form-item>
            <el-form-item prop="email">
              <el-input
                v-model="registerForm.email"
                placeholder="通知邮箱（选填，用于到期/预约邮件提醒）"
                size="large"
                maxlength="100"
                clearable
                data-testid="register-email"
              />
            </el-form-item>
            <el-form-item prop="password">
              <el-input
                v-model="registerForm.password"
                type="password"
                placeholder="密码（8-30 位，含字母和数字）"
                size="large"
                show-password
                data-testid="register-password"
              >
                <template #prefix
                  ><el-icon><Lock /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-form-item prop="confirmPassword">
              <el-input
                v-model="registerForm.confirmPassword"
                type="password"
                placeholder="再次输入密码"
                size="large"
                show-password
                data-testid="register-confirm"
              >
                <template #prefix
                  ><el-icon><Lock /></el-icon
                ></template>
              </el-input>
            </el-form-item>
            <el-button
              class="btn-primary-full"
              type="primary"
              size="large"
              :loading="registering"
              data-testid="register-submit"
              @click="handleRegister"
            >
              注册并登录
            </el-button>
          </el-form>

          <div class="mode-switch">
            <span>已有账号？</span>
            <el-button link type="primary" data-testid="back-login" @click="switchMode('login')">
              返回登录
            </el-button>
          </div>
        </template>

        <div class="tech-line">
          <el-icon :size="13"><Reading /></el-icon>
          <span>Spring Boot 3.2 · Vue 3 · MySQL 8</span>
        </div>
      </div>
    </main>
  </div>
</template>

<script setup>
import { ref, reactive } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { ROLE_HOME, setupDynamicRoutes } from '@/router'
import { msg } from '@/utils/message'
import { roleText } from '@/utils/dict'

const router = useRouter()
const userStore = useUserStore()

/** 演示账号一键登录开关：开发环境 true，生产构建 false（见 .env.*） */
const showQuickLogin = import.meta.env.VITE_DEMO_QUICK_LOGIN === 'true'

const formRef = ref(null)
const loading = ref(false)
const form = reactive({ username: '', password: '' })

const rules = {
  username: [{ required: true, message: '请输入登录名', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

// —— 读者自助注册（与登录同一个卡片切换，不新增页面/路由）——
const mode = ref('login')
const registerRef = ref(null)
const registering = ref(false)
const registerForm = reactive({
  username: '',
  realName: '',
  phone: '',
  gender: 0,
  email: '',
  password: '',
  confirmPassword: ''
})

function validateConfirm(rule, value, callback) {
  if (value !== registerForm.password) {
    callback(new Error('两次输入的密码不一致'))
  } else {
    callback()
  }
}

const registerRules = {
  username: [
    { required: true, message: '请输入登录名', trigger: 'blur' },
    {
      pattern: /^[A-Za-z][A-Za-z0-9_]{2,29}$/,
      message: '登录名需以字母开头，仅含字母、数字、下划线，长度 3-30 位',
      trigger: 'blur'
    }
  ],
  realName: [{ required: true, message: '请输入真实姓名', trigger: 'blur' }],
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '手机号格式不正确', trigger: 'blur' }
  ],
  email: [
    {
      validator: (rule, value, callback) => {
        if (!value || /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value)) callback()
        else callback(new Error('邮箱格式不正确'))
      },
      trigger: 'blur'
    }
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    {
      pattern: /^(?=.*[A-Za-z])(?=.*\d).{8,30}$/,
      message: '密码需 8-30 位，且同时包含字母和数字',
      trigger: 'blur'
    }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    { validator: validateConfirm, trigger: 'blur' }
  ]
}

function switchMode(next) {
  mode.value = next
  // 切换时清掉上一次的校验红字，避免登录页残留注册表单的错误提示
  if (next === 'login') registerRef.value?.clearValidate()
  else formRef.value?.clearValidate()
}

async function handleRegister() {
  await registerRef.value.validate(async (valid) => {
    if (!valid) return
    registering.value = true
    try {
      const user = await userStore.register({
        username: registerForm.username,
        realName: registerForm.realName,
        phone: registerForm.phone,
        gender: registerForm.gender,
        email: registerForm.email,
        password: registerForm.password
      })
      msg.success('注册成功，欢迎你，' + user.realName)
      setupDynamicRoutes(user.role)
      router.push(ROLE_HOME[user.role] || '/book-search')
    } catch (e) {
      // 错误提示已由响应拦截器统一处理
    } finally {
      registering.value = false
    }
  })
}

async function handleLogin() {
  await formRef.value.validate(async (valid) => {
    if (!valid) return
    loading.value = true
    try {
      const user = await userStore.login({ ...form })
      msg.success('欢迎回来，' + user.realName + '（' + roleText(user.role) + '）')
      setupDynamicRoutes(user.role)
      router.push(ROLE_HOME[user.role] || '/dashboard')
    } catch (e) {
      // 错误提示已由响应拦截器统一处理
    } finally {
      loading.value = false
    }
  })
}

async function quickLogin(username) {
  // 生产构建默认关闭：一键登录包含管理员账号，不能成为部署环境的提权入口
  if (!showQuickLogin) return
  form.username = username
  form.password = '123456'
  loading.value = true
  try {
    const user = await userStore.login({ username, password: '123456' })
    msg.success('欢迎回来，' + user.realName + '（' + roleText(user.role) + '）')
    setupDynamicRoutes(user.role)
    router.push(ROLE_HOME[user.role] || '/dashboard')
  } catch (e) {
    // 统一拦截器已提示
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
/* ============================================================
   登录页 · 左品牌区（45%）+ 右表单区（55%）
   令牌：颜色/间距/圆角全部走 --libms-* 与 --el-color-*，本文件无十六进制色值
   ============================================================ */

.login-page {
  display: flex;
  box-sizing: border-box;
  /* dvh 让手机浏览器地址栏收放时自动贴合；旧浏览器回退到 vh */
  min-height: 100vh;
  min-height: 100dvh;
  background: var(--libms-bg-subtle);
}

/* ===== 左：品牌区 ===== */
.brand-side {
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  box-sizing: border-box;
  width: 45%;
  padding: var(--libms-space-2xl) clamp(24px, 4vw, 64px);
  overflow: hidden;
  color: var(--libms-text-inverse);
  background-color: var(--el-color-primary);
  /* 上层极淡斜纹（避免「一整块蓝」），下层 160° 同色系渐变 */
  background-image:
    repeating-linear-gradient(45deg, rgba(255, 255, 255, 0.035) 0 1px, transparent 1px 26px),
    linear-gradient(160deg, var(--el-color-primary) 0%, var(--el-color-primary-dark-2) 100%);
}

.brand-inner {
  /* fit-content 让块宽收缩到文字实际宽度，配合 .brand-side 的 align-items:center
     才是「文字居中」；若用 width:100% 则块居中而文字靠左，视觉重心会偏左 */
  width: fit-content;
  max-width: 380px;
  text-align: left;
}

.brand-name {
  font-size: 30px;
  font-weight: 600;
  line-height: 1.2;
  letter-spacing: 0.5px;
}

.brand-sub {
  margin-top: var(--libms-space-sm);
  font-size: 20px;
  font-weight: 500;
  line-height: 1.3;
}

.brand-desc {
  margin: var(--libms-space-xl) 0 0;
  font-size: 14px;
  line-height: 1.7;
  opacity: 0.8;
}

.brand-feats {
  margin-top: var(--libms-space-lg);
  font-size: 13px;
  letter-spacing: 2px;
  opacity: 0.8;
}

/* ===== 右：表单区 ===== */
.form-side {
  display: flex;
  flex: 1;
  justify-content: center;
  box-sizing: border-box;
  padding: var(--libms-space-2xl) var(--libms-space-xl);
  /* 内容超出视口时（注册态 7 字段）可滚动，不会裁掉顶部 */
  overflow-y: auto;
}

.form-wrap {
  width: 100%;
  max-width: 400px;
  /* margin:auto 而非 align-items:center：内容矮时上下均分居中，
     内容高时自动退化为从顶部开始，避免 flex 居中的裁顶问题 */
  margin: auto;
  animation: loginFormIn 0.5s cubic-bezier(0.25, 0.46, 0.45, 0.94) both;
}

.login-title {
  margin: 0;
  font-size: 36px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--libms-text-primary);
}

.login-sub {
  margin: var(--libms-space-sm) 0 0;
  font-size: var(--libms-font-body);
  line-height: 1.6;
  color: var(--libms-text-secondary);
}

.login-form {
  margin-top: var(--libms-space-xl);
}

/* 主操作按钮：44px 高于输入框 40px，刻意加重主操作 */
.btn-primary-full {
  width: 100%;
  height: 44px;
  font-size: 15px;
  letter-spacing: 2px;
}

.select-full {
  width: 100%;
}

.mode-switch {
  display: flex;
  align-items: center;
  gap: var(--libms-space-xs);
  margin-top: var(--libms-space-lg);
  font-size: var(--libms-font-body);
  color: var(--libms-text-secondary);
}

/* ===== 演示账号：视觉降级，但保留键盘焦点环 ===== */
.demo-area {
  margin-top: var(--libms-space-xl);
  padding-top: var(--libms-space-lg);
  border-top: 1px dashed var(--libms-border-light);
}

.demo-label {
  font-size: var(--libms-font-aux);
  color: var(--libms-text-secondary);
}

.demo-btns {
  display: flex;
  flex-wrap: wrap;
  gap: var(--libms-space-sm);
  margin-top: var(--libms-space-md);
}

.demo-btn {
  flex: 1 1 0;
  min-width: 100px;
  margin: 0;
  font-size: var(--libms-font-secondary);
}

.tech-line {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--libms-space-xs);
  margin-top: var(--libms-space-2xl);
  font-size: var(--libms-font-aux);
  color: var(--libms-text-secondary);
}

/* 表单入场：只播一次，不循环 */
@keyframes loginFormIn {
  from {
    opacity: 0;
    transform: translateX(12px);
  }
  to {
    opacity: 1;
    transform: translateX(0);
  }
}

@media (prefers-reduced-motion: reduce) {
  .form-wrap {
    animation: none;
  }
}

/* ===== ≤1100px：品牌区收成顶部横幅，表单单列 ===== */
@media (max-width: 1100px) {
  .login-page {
    flex-direction: column;
  }

  .brand-side {
    justify-content: flex-start;
    width: 100%;
    padding: var(--libms-space-xl);
  }

  .brand-inner {
    display: flex;
    flex-wrap: wrap;
    align-items: baseline;
    gap: var(--libms-space-xs) var(--libms-space-sm);
  }

  .brand-name {
    font-size: 22px;
  }

  .brand-sub {
    margin-top: 0;
    font-size: 15px;
  }

  /* 窄屏省略定位语与功能词，只留品牌名与系统名 */
  .brand-desc,
  .brand-feats {
    display: none;
  }

  .form-side {
    padding: var(--libms-space-xl) var(--libms-space-lg) var(--libms-space-2xl);
  }

  .login-title {
    font-size: 28px;
  }
}
</style>
