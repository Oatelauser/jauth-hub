import { createApp } from 'vue'
import 'element-plus/es/components/button/style/css'
import './styles/tokens.css'
import App from './App.vue'
import { messages } from './locales/messages'

document.title = messages.auth.login.title + ' · JAuth Hub'
createApp(App).mount('#app')