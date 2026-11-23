import { LinkButton } from '../components/ui';

export default function NotFound({ what = 'trang' }: { what?: string }) {
  return (
    <div className="mx-auto flex max-w-md flex-col items-center gap-3 py-24 text-center">
      <div className="text-[64px] font-bold leading-none text-brand-600">404</div>
      <h1 className="text-header text-default-font">Không tìm thấy {what}</h1>
      <p className="text-body text-subtext-color">Đường dẫn có thể đã đổi hoặc nội dung đã bị gỡ.</p>
      <div className="mt-2 flex gap-2"><LinkButton to="/" variant="primary">Về trang chủ</LinkButton><LinkButton to="/articles">Xem bài viết</LinkButton></div>
    </div>
  );
}

/** Đã đăng nhập nhưng vai trò không có quyền vào mục này (ma trận phân quyền). */
export function Forbidden() {
  return (
    <div className="mx-auto flex max-w-md flex-col items-center gap-3 py-24 text-center">
      <div className="text-[64px] font-bold leading-none text-brand-600">403</div>
      <h1 className="text-header text-default-font">Bạn không có quyền vào mục này</h1>
      <p className="text-body text-subtext-color">Vai trò của bạn chưa được cấp chức năng này. Hãy liên hệ quản trị viên nếu bạn cần dùng.</p>
      <div className="mt-2 flex gap-2"><LinkButton to="/" variant="primary">Về trang chủ</LinkButton></div>
    </div>
  );
}
