import type { ThemeConfig } from 'antd';

export const forgeTheme: ThemeConfig = {
  token: {
    colorPrimary: '#4f46e5',
    colorInfo: '#1f6feb',
    colorSuccess: '#0e9f6e',
    colorWarning: '#c2740b',
    colorError: '#d92d20',
    colorText: '#0f172a',
    colorTextSecondary: '#6b7a90',
    colorBorder: '#e5e9f2',
    colorBgLayout: '#f5f7fb',
    borderRadius: 9,
    borderRadiusLG: 12,
    fontFamily:
      '-apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif',
  },
  components: {
    Layout: {
      bodyBg: '#f5f7fb',
      headerBg: '#ffffff',
      siderBg: '#0d1526',
    },
    Menu: {
      darkItemBg: '#0d1526',
      darkSubMenuItemBg: '#0d1526',
      darkItemColor: '#b9c5d8',
      darkItemHoverBg: 'rgba(255, 255, 255, 0.06)',
      darkItemSelectedBg: 'rgba(79, 70, 229, 0.22)',
      darkItemSelectedColor: '#ffffff',
      darkGroupTitleColor: '#5d6b84',
      itemMarginInline: 6,
    },
    Table: {
      headerBg: '#fafbfe',
      headerColor: '#6b7a90',
      borderColor: '#eef1f7',
      rowHoverBg: '#fafbff',
    },
    Card: {
      headerBg: 'transparent',
    },
    Button: {
      fontWeight: 550,
    },
  },
};
