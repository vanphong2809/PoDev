import { useNavigation } from '@react-navigation/native';
import type { NativeStackNavigationProp } from '@react-navigation/native-stack';

export type RootStackParamList = {
  Tabs: undefined;
  Topic: { slug: string };
  Article: { slug: string };
  Question: { id: string };
  Search: undefined;
  Saved: undefined;
  Progress: undefined;
  MockSetup: undefined;
  MockRun: { id: string };
  MockResult: { id: string };
  Login: undefined;
  Register: undefined;
};
export type TabParamList = { Home: undefined; Articles: undefined; Questions: undefined; Review: undefined; Me: undefined };

export const useNav = () => useNavigation<NativeStackNavigationProp<RootStackParamList>>();
