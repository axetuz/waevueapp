use crate::CallError;
use std::{
    ffi::c_void,
    fs::OpenOptions,
    io,
    os::windows::{
        fs::OpenOptionsExt,
        io::{AsRawHandle, IntoRawHandle},
    },
    ptr::null_mut,
    time::Duration,
};
use tokio::net::windows::named_pipe::{NamedPipeClient, NamedPipeServer, ServerOptions};
use windows_sys::Win32::{
    Foundation::{CloseHandle, ERROR_PIPE_BUSY, HANDLE, LocalFree},
    Security::{
        Authorization::{
            ConvertSidToStringSidW, ConvertStringSecurityDescriptorToSecurityDescriptorW,
            GetSecurityInfo, SE_KERNEL_OBJECT,
        },
        GetTokenInformation, IsWellKnownSid, OWNER_SECURITY_INFORMATION, PSECURITY_DESCRIPTOR,
        PSID, RevertToSelf, SECURITY_ATTRIBUTES, TOKEN_QUERY, TOKEN_USER, TokenUser,
        WinBuiltinAdministratorsSid, WinLocalSystemSid,
    },
    Storage::FileSystem::{
        FILE_FLAG_OVERLAPPED, FILE_READ_ATTRIBUTES, FILE_READ_DATA, FILE_WRITE_ATTRIBUTES,
        FILE_WRITE_DATA, READ_CONTROL, SECURITY_IDENTIFICATION, SYNCHRONIZE,
    },
    System::{
        Pipes::ImpersonateNamedPipeClient,
        Threading::{GetCurrentProcess, GetCurrentThread, OpenProcessToken, OpenThreadToken},
    },
};

const PIPE: &str = r"\\.\pipe\app.waevue.service";

/// What the app needs of the pipe. FILE_CREATE_PIPE_INSTANCE, a part of the usual write access, is left out:
/// with it any program could open a second end of the pipe and answer in place of the service.
const ACCESS: u32 = FILE_READ_DATA
    | FILE_WRITE_DATA
    | FILE_READ_ATTRIBUTES
    | FILE_WRITE_ATTRIBUTES
    | READ_CONTROL
    | SYNCHRONIZE;

pub type Connection = NamedPipeServer;

pub struct Listener {
    security: Descriptor,
    next: NamedPipeServer,
}

struct Descriptor(PSECURITY_DESCRIPTOR);

// SAFETY: the descriptor is only read after it has been made.
unsafe impl Send for Descriptor {}

impl Descriptor {
    /// Nobody from the network. The system and administrators have the pipe, people at this computer
    /// may use it.
    fn new() -> io::Result<Self> {
        // While developing, the service may run in a console as the user, who then owns the pipe.
        let owner = if cfg!(debug_assertions) {
            "(A;;GA;;;OW)"
        } else {
            ""
        };
        let text = format!("D:P(D;;GA;;;NU)(A;;GA;;;SY)(A;;GA;;;BA)(A;;{ACCESS:#x};;;IU){owner}");
        let wide: Vec<u16> = text.encode_utf16().chain([0]).collect();
        let mut descriptor = null_mut();
        // SAFETY: the text ends with a zero, the result is freed in Drop.
        let ok = unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                wide.as_ptr(),
                1,
                &mut descriptor,
                null_mut(),
            )
        };
        if ok == 0 {
            Err(io::Error::last_os_error())
        } else {
            Ok(Self(descriptor))
        }
    }

    fn pipe(&self, first: bool) -> io::Result<NamedPipeServer> {
        let mut attributes = SECURITY_ATTRIBUTES {
            nLength: size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: self.0,
            bInheritHandle: 0,
        };
        let mut options = ServerOptions::new();
        // The first one fails when the name is taken: the service then does not start on a stranger's pipe.
        options
            .first_pipe_instance(first)
            .reject_remote_clients(true);
        // SAFETY: the attributes and the descriptor live through the call.
        unsafe {
            options
                .create_with_security_attributes_raw(PIPE, (&raw mut attributes).cast::<c_void>())
        }
    }
}

impl Drop for Descriptor {
    fn drop(&mut self) {
        // SAFETY: allocated by ConvertStringSecurityDescriptorToSecurityDescriptorW.
        unsafe { LocalFree(self.0) };
    }
}

impl Listener {
    pub fn new() -> io::Result<Self> {
        let security = Descriptor::new()?;
        let next = security.pipe(true)?;
        Ok(Self { security, next })
    }

    pub async fn accept(&mut self) -> io::Result<Connection> {
        self.next.connect().await?;
        match self.security.pipe(false) {
            Ok(next) => Ok(std::mem::replace(&mut self.next, next)),
            Err(e) => {
                // Without another end of the pipe this one has to serve the next caller.
                self.next.disconnect()?;
                Err(e)
            }
        }
    }
}

/// The user at the other end, as the system knows it. Windows tells it once something has been read.
pub fn peer(pipe: &Connection) -> Option<String> {
    struct Revert;
    impl Drop for Revert {
        fn drop(&mut self) {
            // SAFETY: no arguments. Going on as somebody else would be worse than not going on.
            if unsafe { RevertToSelf() } == 0 {
                std::process::abort();
            }
        }
    }
    let mut token: HANDLE = null_mut();
    {
        // SAFETY: the handle is a pipe that is open.
        if unsafe { ImpersonateNamedPipeClient(pipe.as_raw_handle()) } == 0 {
            return None;
        }
        let _revert = Revert;
        // SAFETY: the token is closed below.
        if unsafe { OpenThreadToken(GetCurrentThread(), TOKEN_QUERY, 1, &mut token) } == 0 {
            return None;
        }
    }
    let sid = token_user(token);
    // SAFETY: opened above.
    unsafe { CloseHandle(token) };
    sid
}

fn own_user() -> Option<String> {
    let mut token: HANDLE = null_mut();
    // SAFETY: the token is closed after its use.
    unsafe {
        if OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &mut token) == 0 {
            return None;
        }
        let user = token_user(token);
        CloseHandle(token);
        user
    }
}

fn token_user(token: HANDLE) -> Option<String> {
    // A TOKEN_USER with the longest SID takes less than 100 bytes; u64 gives it the alignment.
    let mut buffer = [0u64; 32];
    let mut size = size_of_val(&buffer) as u32;
    // SAFETY: the buffer is as long as it says.
    if unsafe {
        GetTokenInformation(
            token,
            TokenUser,
            buffer.as_mut_ptr().cast(),
            size,
            &mut size,
        )
    } == 0
    {
        return None;
    }
    // SAFETY: filled by the call above, and the SID lies in the same buffer.
    sid_text(unsafe { (*buffer.as_ptr().cast::<TOKEN_USER>()).User.Sid })
}

fn sid_text(sid: PSID) -> Option<String> {
    let mut text: *mut u16 = null_mut();
    // SAFETY: the caller has a valid SID; the text is freed here.
    unsafe {
        if ConvertSidToStringSidW(sid, &mut text) == 0 {
            return None;
        }
        let length = (0..).take_while(|&i| *text.add(i) != 0).count();
        let result = String::from_utf16(std::slice::from_raw_parts(text, length)).ok();
        LocalFree(text.cast());
        result
    }
}

/// Whether this user may act for everyone.
pub fn is_admin(user: &str) -> bool {
    user == "S-1-5-18"
}

pub async fn connect() -> Result<NamedPipeClient, CallError> {
    let mut attempts = 0;
    let file = loop {
        // The service may learn who asks, but not act in their name.
        let opened = OpenOptions::new()
            .access_mode(ACCESS)
            .custom_flags(FILE_FLAG_OVERLAPPED)
            .security_qos_flags(SECURITY_IDENTIFICATION)
            .open(PIPE);
        match opened {
            Ok(file) => break file,
            Err(e) if e.raw_os_error() == Some(ERROR_PIPE_BUSY as i32) && attempts < 40 => {
                attempts += 1;
                tokio::time::sleep(Duration::from_millis(25)).await;
            }
            Err(e) if e.kind() == io::ErrorKind::PermissionDenied => {
                return Err(CallError::Untrusted);
            }
            Err(_) => return Err(CallError::Absent),
        }
    };
    if !owned_by_system(file.as_raw_handle()) {
        return Err(CallError::Untrusted);
    }
    // SAFETY: a pipe opened for overlapped use, and the only owner of the handle from here on.
    unsafe { NamedPipeClient::from_raw_handle(file.into_raw_handle()) }.map_err(CallError::Broken)
}

/// A program without administrator rights cannot make a pipe that belongs to the system or to them.
fn owned_by_system(pipe: HANDLE) -> bool {
    let mut owner: PSID = null_mut();
    let mut descriptor = null_mut();
    // SAFETY: the owner points into the descriptor, which is freed after its last use.
    unsafe {
        let failed = GetSecurityInfo(
            pipe,
            SE_KERNEL_OBJECT,
            OWNER_SECURITY_INFORMATION,
            &mut owner,
            null_mut(),
            null_mut(),
            null_mut(),
            &mut descriptor,
        );
        if failed != 0 || owner.is_null() {
            return false;
        }
        let trusted = IsWellKnownSid(owner, WinLocalSystemSid) != 0
            || IsWellKnownSid(owner, WinBuiltinAdministratorsSid) != 0
            // While developing, the service may run in a console without administrator rights.
            || cfg!(debug_assertions) && sid_text(owner).is_some_and(|owner| own_user() == Some(owner));
        LocalFree(descriptor);
        trusted
    }
}
