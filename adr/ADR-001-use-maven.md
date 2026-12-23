# ADR-001: Dùng Maven và giữ Spring Boot 3.x

- Trạng thái: Chấp nhận
- Quyết định: Maven + Maven Wrapper. Giữ Spring Boot 3.x (Java 21) thay vì 4.2.x trong spec, vì thư viện bên thứ ba (springdoc, JWT, MapStruct...) cần kiểm tra tương thích với 4.x. Không trộn API giữa hai thế hệ.
- Đánh đổi: không dùng tính năng mới của 4.x; có thể nâng cấp sau như một thay đổi riêng.
