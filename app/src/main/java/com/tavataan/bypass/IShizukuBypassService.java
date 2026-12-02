package com.tavataan.bypass;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * Standard Android Binder/IInterface implementation equivalent to aidl-generated
 * IShizukuBypassService (allows compilation on ARM64 hosts without x86-64 aidl binary).
 */
public interface IShizukuBypassService extends IInterface {
    String DESCRIPTOR = "com.tavataan.bypass.IShizukuBypassService";

    boolean isAlive() throws RemoteException;
    String setPassThrough(int value) throws RemoteException;
    String installHelperApk(byte[] apkBytes, String helperPkg) throws RemoteException;
    void destroy() throws RemoteException;

    abstract class Stub extends Binder implements IShizukuBypassService {
        static final int TRANSACTION_isAlive = IBinder.FIRST_CALL_TRANSACTION + 0;
        static final int TRANSACTION_setPassThrough = IBinder.FIRST_CALL_TRANSACTION + 1;
        static final int TRANSACTION_installHelperApk = IBinder.FIRST_CALL_TRANSACTION + 2;
        static final int TRANSACTION_destroy = 16777114; // Shizuku destroy transaction

        public Stub() {
            this.attachInterface(this, DESCRIPTOR);
        }

        public static IShizukuBypassService asInterface(IBinder obj) {
            if (obj == null) return null;
            IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
            if (iin instanceof IShizukuBypassService) {
                return (IShizukuBypassService) iin;
            }
            return new Proxy(obj);
        }

        @Override
        public IBinder asBinder() {
            return this;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            switch (code) {
                case INTERFACE_TRANSACTION: {
                    reply.writeString(DESCRIPTOR);
                    return true;
                }
                case TRANSACTION_isAlive: {
                    data.enforceInterface(DESCRIPTOR);
                    boolean res = this.isAlive();
                    reply.writeNoException();
                    reply.writeInt(res ? 1 : 0);
                    return true;
                }
                case TRANSACTION_setPassThrough: {
                    data.enforceInterface(DESCRIPTOR);
                    int value = data.readInt();
                    String res = this.setPassThrough(value);
                    reply.writeNoException();
                    reply.writeString(res);
                    return true;
                }
                case TRANSACTION_installHelperApk: {
                    data.enforceInterface(DESCRIPTOR);
                    byte[] apkBytes = data.createByteArray();
                    String helperPkg = data.readString();
                    String res = this.installHelperApk(apkBytes, helperPkg);
                    reply.writeNoException();
                    reply.writeString(res);
                    return true;
                }
                case TRANSACTION_destroy: {
                    data.enforceInterface(DESCRIPTOR);
                    this.destroy();
                    return true;
                }
                default:
                    return super.onTransact(code, data, reply, flags);
            }
        }

        private static class Proxy implements IShizukuBypassService {
            private final IBinder mRemote;

            Proxy(IBinder remote) {
                mRemote = remote;
            }

            @Override
            public IBinder asBinder() {
                return mRemote;
            }

            @Override
            public boolean isAlive() throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    mRemote.transact(TRANSACTION_isAlive, data, reply, 0);
                    reply.readException();
                    return reply.readInt() != 0;
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public String setPassThrough(int value) throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    data.writeInt(value);
                    mRemote.transact(TRANSACTION_setPassThrough, data, reply, 0);
                    reply.readException();
                    return reply.readString();
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public String installHelperApk(byte[] apkBytes, String helperPkg) throws RemoteException {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    data.writeByteArray(apkBytes);
                    data.writeString(helperPkg);
                    mRemote.transact(TRANSACTION_installHelperApk, data, reply, 0);
                    reply.readException();
                    return reply.readString();
                } finally {
                    reply.recycle();
                    data.recycle();
                }
            }

            @Override
            public void destroy() throws RemoteException {
                Parcel data = Parcel.obtain();
                try {
                    data.writeInterfaceToken(DESCRIPTOR);
                    mRemote.transact(TRANSACTION_destroy, data, null, IBinder.FLAG_ONEWAY);
                } finally {
                    data.recycle();
                }
            }
        }
    }
}
