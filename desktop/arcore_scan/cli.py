import argparse
from .scan import Scan
from .synthetic import create
from .reconstruct import Settings, reconstruct, export

def main():
    p=argparse.ArgumentParser(description='Offline ARCore scan tools')
    commands=p.add_subparsers(dest='command',required=True)
    demo=commands.add_parser('synthetic'); demo.add_argument('destination')
    validate=commands.add_parser('validate'); validate.add_argument('scan'); validate.add_argument('--recover',action='store_true')
    build=commands.add_parser('reconstruct'); build.add_argument('scan'); build.add_argument('output'); build.add_argument('--mesh',action='store_true'); build.add_argument('--source',choices=['raw','dense'],default='raw'); build.add_argument('--voxel',type=float,default=.02)
    build.add_argument('--photo-textures',action='store_true',help='Project captured photos onto a mesh for GLB or OBJ')
    nas=commands.add_parser('upload'); nas.add_argument('file'); nas.add_argument('server'); nas.add_argument('share'); nas.add_argument('--folder',default=''); nas.add_argument('--username',required=True)
    args=p.parse_args()
    if args.command=='synthetic':
        print(create(args.destination)); return
    if args.command=='upload':
        from getpass import getpass
        from .nas import upload_file
        print(upload_file(args.file,args.server,args.share,args.folder,args.username,getpass('NAS password: '),lambda n:print(f'{n:.0%}')))
        return
    scan=Scan(args.scan,recover=getattr(args,'recover',False))
    if args.command=='validate':
        print(f'{len(scan.frames)} frames validated',scan.validate()); return
    result=reconstruct(scan,Settings(source=args.source,voxel=args.voxel,truncation=max(.06,args.voxel*3),photo_textures=args.photo_textures),mesh=args.mesh,progress=lambda n:print(f'{n}%'))
    export(result,args.output)

if __name__=='__main__':
    main()
