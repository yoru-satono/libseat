"""Explicit administrative setup, restricted to the named local demo source."""
import argparse
import json
import os
from psycopg import sql
from ingestion.config import Config
from ingestion.demo import source_admin
from ingestion.api_probe import account,request


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('command',choices=('app-role','admin-account','check-identity'))
    args=parser.parse_args(); config=Config.from_env()
    with source_admin(config) as conn:
        if conn.execute('select source_id from m1_demo_identity').fetchone() != (config.source_id,):
            raise ValueError('Demo identity mismatch')
        if args.command=='app-role':
            name=os.environ['M3_APP_USER']; role=sql.Identifier(name)
            if not conn.execute('select 1 from pg_roles where rolname=%s',(name,)).fetchone():
                conn.execute(sql.SQL('create role {} login nosuperuser nocreatedb nocreaterole password {}').format(role,sql.Literal(os.environ['M3_APP_PASSWORD'])))
            conn.execute(sql.SQL('grant connect on database libseat_demo to {}').format(role))
            conn.execute(sql.SQL('grant usage on schema public to {}').format(role))
            conn.execute(sql.SQL('grant select,insert,update,delete on all tables in schema public to {}').format(role))
            conn.execute(sql.SQL('revoke all on public.m1_demo_identity from {}').format(role))
            conn.execute(sql.SQL('grant usage,select on all sequences in schema public to {}').format(role))
        elif args.command=='admin-account':
            name=os.environ['M3_DEMO_ADMIN_USER']; password=os.environ['M3_DEMO_ADMIN_PASSWORD']
            exists=conn.execute('select role::text,status::text from users where user_no=%s',(name,)).fetchone()
            if exists:
                if exists!=('ADMIN','ACTIVE'):
                    raise ValueError('Existing demo account is not an active administrator')
                request('/auth/login',{'userNo':name,'password':password})
            else:
                token=account(name,password)
                user=request('/users/me',token=token)
                conn.execute("update users set role='ADMIN' where user_id=%s",(user['id'],))
        else:
            from ingestion.config import connect
            with connect(config.target,admin=True) as target:
                if target.execute('select source_id,fingerprint from meta.source_binding').fetchone() != (config.source_id,config.fingerprint):
                    raise ValueError('Warehouse identity mismatch')
    print(json.dumps({'demo_setup':args.command,'status':'complete'}))


if __name__=='__main__':
    main()
