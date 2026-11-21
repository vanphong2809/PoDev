import { ActivityIndicator, Text, View } from 'react-native';
import { NavigationContainer, DefaultTheme, DarkTheme } from '@react-navigation/native';
import { createNativeStackNavigator } from '@react-navigation/native-stack';
import { createBottomTabNavigator } from '@react-navigation/bottom-tabs';
import { SafeAreaProvider } from 'react-native-safe-area-context';
import { StatusBar } from 'expo-status-bar';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ApiError } from './src/api/client';
import { AuthProvider, useAuth } from './src/lib/auth';
import { ThemeProvider, useTheme } from './src/lib/theme';
import type { RootStackParamList, TabParamList } from './src/nav';
import { ArticlesScreen, QuestionsScreen, SearchScreen } from './src/screens/Lists';
import { ArticleScreen } from './src/screens/Reader';
import { QuestionScreen } from './src/screens/QuestionScreen';
import { ReviewScreen } from './src/screens/ReviewScreen';
import { MockResultScreen, MockRunScreen, MockSetupScreen } from './src/screens/MockScreens';
import { AuthScreen, HomeScreen, MeScreen, ProgressScreen, SavedScreen, TopicScreen } from './src/screens/Misc';

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,
      refetchOnWindowFocus: false,
      retry: (n, e) => !(e instanceof ApiError && e.status >= 400 && e.status < 500) && n < 2,
    },
  },
});

const Stack = createNativeStackNavigator<RootStackParamList>();
const Tab = createBottomTabNavigator<TabParamList>();

const TAB_ICON: Record<keyof TabParamList, string> = { Home: '⌂', Articles: '▤', Questions: '?', Review: '↻', Me: '◉' };

function Tabs() {
  const { c } = useTheme();
  return (
    <Tab.Navigator screenOptions={({ route }) => ({
      headerShown: false,
      tabBarActiveTintColor: c.brand, tabBarInactiveTintColor: c.tertiary,
      tabBarStyle: { backgroundColor: c.bg, borderTopColor: c.border },
      tabBarIcon: ({ color }) => <Text style={{ color, fontSize: 20, lineHeight: 24 }}>{TAB_ICON[route.name]}</Text>,
    })}>
      <Tab.Screen name="Home" component={HomeScreen} options={{ title: 'Trang chủ' }} />
      <Tab.Screen name="Articles" component={ArticlesScreen} options={{ title: 'Bài viết' }} />
      <Tab.Screen name="Questions" component={QuestionsScreen} options={{ title: 'Câu hỏi' }} />
      <Tab.Screen name="Review" component={ReviewScreen} options={{ title: 'Ôn tập' }} />
      <Tab.Screen name="Me" component={MeScreen} options={{ title: 'Tôi' }} />
    </Tab.Navigator>
  );
}

function Root() {
  const { c, isDark } = useTheme();
  const { loading } = useAuth();
  const base = isDark ? DarkTheme : DefaultTheme;
  if (loading) return <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center', backgroundColor: c.bg }}><ActivityIndicator color={c.brand} /></View>;
  return (
    <NavigationContainer theme={{ ...base, colors: { ...base.colors, background: c.bg, card: c.bg, text: c.text, border: c.border, primary: c.brand } }}>
      <StatusBar style={isDark ? 'light' : 'dark'} />
      <Stack.Navigator screenOptions={{ headerBackTitle: 'Quay lại' }}>
        <Stack.Screen name="Tabs" component={Tabs} options={{ headerShown: false }} />
        <Stack.Screen name="Topic" component={TopicScreen} options={{ title: 'Chủ đề' }} />
        <Stack.Screen name="Article" component={ArticleScreen} />
        <Stack.Screen name="Question" component={QuestionScreen} options={{ title: 'Câu hỏi' }} />
        <Stack.Screen name="Search" component={SearchScreen} options={{ title: 'Tìm kiếm' }} />
        <Stack.Screen name="Saved" component={SavedScreen} options={{ title: 'Đã lưu' }} />
        <Stack.Screen name="Progress" component={ProgressScreen} options={{ title: 'Tiến độ' }} />
        <Stack.Screen name="MockSetup" component={MockSetupScreen} options={{ title: 'Phỏng vấn thử' }} />
        <Stack.Screen name="MockRun" component={MockRunScreen} options={{ title: 'Phỏng vấn thử', gestureEnabled: false }} />
        <Stack.Screen name="MockResult" component={MockResultScreen} options={{ title: 'Kết quả', headerBackVisible: false }} />
        <Stack.Screen name="Login" component={AuthScreen} options={{ title: 'Đăng nhập', presentation: 'modal' }} />
        <Stack.Screen name="Register" component={AuthScreen} options={{ title: 'Đăng ký', presentation: 'modal' }} />
      </Stack.Navigator>
    </NavigationContainer>
  );
}

export default function App() {
  return (
    <SafeAreaProvider>
      <QueryClientProvider client={queryClient}>
        <ThemeProvider>
          <AuthProvider><Root /></AuthProvider>
        </ThemeProvider>
      </QueryClientProvider>
    </SafeAreaProvider>
  );
}
