//! Both ends of the real channel in one process. On Unix the socket belongs to root, see tests/tunnel.py.
#![cfg(windows)]

use std::time::Duration;
use waevue_ipc::{
    CallError, Listener, Request, Status, call, is_admin, peer, read_frame, write_frame,
};

#[tokio::test]
async fn the_service_knows_who_asks() {
    let limit = Duration::from_secs(5);
    let mut listener = match Listener::new() {
        Ok(listener) => listener,
        // The service of this computer has the name: nobody may take it as well.
        Err(e) => return eprintln!("skipped, a service is running: {e}"),
    };
    assert!(
        Listener::new().is_err(),
        "a second service got the same name"
    );
    let service = async {
        let mut connection = listener.accept().await.unwrap();
        let request: Request = read_frame(&mut connection).await.unwrap();
        assert!(matches!(request, Request::Status));
        let user = peer(&connection).expect("the user is not known");
        assert!(user.starts_with("S-1-5-") && !is_admin(&user), "{user}");
        write_frame(&mut connection, &Ok::<_, String>(Status::default()))
            .await
            .unwrap();
        let mut end = [0];
        let _ = tokio::io::AsyncReadExt::read(&mut connection, &mut end).await;
    };
    let (answer, ()) = tokio::join!(call(&Request::Status, limit), service);
    assert_eq!(answer.unwrap()["phase"], "off");
    drop(listener);
    assert!(matches!(
        call(&Request::Status, limit).await,
        Err(CallError::Absent)
    ));
}
