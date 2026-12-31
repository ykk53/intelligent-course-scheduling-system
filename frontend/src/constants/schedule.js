export const DAYS = ['周一', '周二', '周三', '周四', '周五']
export const PERIODS = ['1-2节', '3-4节', '6-7节', '8-9节', '10-12节']

export const TIME_SLOTS = DAYS.flatMap((day) =>
  PERIODS.map((period, index) => ({
    id: `${day}-${period}`,
    day,
    period,
    periodIndex: index,
  })),
)

export const MOCK_COURSES = [
  { id: 1, name: 'Java程序设计', teacher: '演丁戊', classGroup: '演示软件241;演示软件242', duration: 48, weeks: '1-16周' },
  { id: 2, name: '算法设计与分析', teacher: '演丁丙', classGroup: '演示软件231', duration: 64, weeks: '1-16周' },
  { id: 3, name: '示甲甲', teacher: '示甲乙', classGroup: '演示计算241', duration: 48, weeks: '1-16周' },
  { id: 4, name: '面向对象程序设计', teacher: '演丙甲', classGroup: '演示地理231;演示地理232', duration: 48, weeks: '1-16周' },
  { id: 5, name: 'Web前端开发', teacher: '示甲丙', classGroup: '演示软件232', duration: 32, weeks: '1-16周' },
  { id: 6, name: '计算机网络', teacher: '示甲戊', classGroup: '演示计算241', duration: 48, weeks: '1-16周' },
]

export const DEFAULT_CLASS_GROUPS = ['演示软件231', '演示软件232', '演示软件241', '演示软件242', '演示计算241', '演示地理231', '演示地理232']
